package pt.tecnico.sirs.employeeuiserver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.net.InetAddress;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Limits;
import pt.tecnico.sirs.common.Tls;

/**
 * Entry point of the employees. Login requests go to the Auth server; the requests of a
 * logged-in user go to the Case Manager, with the user's access token.
 * The client only ever holds an opaque session cookie, never the tokens.
 *
 * Expected from the Auth server: POST /login and POST /refresh, which answer
 * 200 {"userId", "role", "accessToken", "accessExpiresIn" (seconds), "refreshToken"},
 * and POST /logout.
 *
 * AUTH_URL and CASES_URL override the addresses of the two servers.
 */
public class EmployeeUIServerApp {

    private static final String COOKIE = "__Host-session";
    private static final String COOKIE_ATTRIBUTES =
        "; Path=/; Secure; HttpOnly; SameSite=Strict";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> MANAGER_ONLY = Set.of(
        "/cases",
        "/cases/assign",
        "/cases/remove-access",
        "/cases/audit",
        "/cases/revoke-certificate"
    );

    private final SessionStore sessions = new SessionStore();
    // login attempts of each client address
    // asking for the nonce of a login: more often than a login, since each login needs one
    /** Logins per minute and address; the tests raise it with LOGIN_ATTEMPTS_PER_MINUTE. A challenge is asked for before each login. */
    private static final int LOGINS_PER_MINUTE = Integer.parseInt(
        System.getenv().getOrDefault("LOGIN_ATTEMPTS_PER_MINUTE", "10")
    );
    private final RateLimiter challengeRequests = new RateLimiter(
        3 * LOGINS_PER_MINUTE,
        Duration.ofMinutes(1),
        Clock.systemUTC()
    );
    private final RateLimiter loginAttempts = new RateLimiter(
        LOGINS_PER_MINUTE,
        Duration.ofMinutes(1),
        Clock.systemUTC()
    );
    private final Backend auth;
    private final Backend cases;

    EmployeeUIServerApp(Backend auth, Backend cases) {
        this.auth = auth;
        this.cases = cases;
    }

    public static void main(String[] args) {
        var env = System.getenv();
        var tls = Tls.clientContext();
        var app = new EmployeeUIServerApp(
            new Backend(
                tls,
                env.getOrDefault("AUTH_URL", "https://10.10.40.11:443")
            ),
            new Backend(
                tls,
                env.getOrDefault("CASES_URL", "https://10.10.50.12:443")
            )
        );

        Javalin.create(config -> {
            Tls.listen(config);
            // evidence passes through here, so the default of about 1 MB is far too small
            config.http.maxRequestSize = Limits.maxRequestBytes();
            config.routes.get("/health", ctx ->
                ctx.json(
                    Map.of("service", "employee-ui-server", "status", "ok")
                )
            );
            config.routes.before(ctx ->
                ctx.header("Cache-Control", "no-store")
            );

            // no session needed
            config.routes.post("/auth/challenge", app::challenge);
            config.routes.post("/auth/login", app::login);

            config.routes.post("/auth/logout", app::logout);

            // session needed, managers only: the commands on accounts and certificates, kept by the Auth server
            config.routes.post("/auth/list-accounts", ctx ->
                app.toAuth(ctx, "/accounts/list")
            );
            config.routes.post("/auth/disable-account", ctx ->
                app.toAuth(ctx, "/accounts/disable")
            );
            config.routes.post("/auth/enable-account", ctx ->
                app.toAuth(ctx, "/accounts/enable")
            );
            config.routes.post("/auth/revoke-certificate", ctx ->
                app.toAuth(ctx, "/certificates/revoke")
            );

            // session needed
            // POST only, so that case ids travel in the body and never in a URL
            config.routes.post("/cases", app::toCaseManager);
            config.routes.post("/cases/<path>", app::toCaseManager);

            config.routes.exception(IOException.class, (e, ctx) -> {
                System.err.println("Internal server unreachable: " + e);
                ctx.status(502).json(Map.of("error", "service unavailable"));
            });
        }).start();
    }

    /** The first step of a login: the Auth server's nonce, which the client signs. Needs no session. */
    private void challenge(Context ctx)
        throws IOException, InterruptedException
    {
        if (!challengeRequests.allow(ctx.ip())) {
            ctx.status(429).json(Map.of("error", "too many attempts"));
            return;
        }
        relay(
            ctx,
            auth.send(
                "POST",
                "/challenge",
                ctx.bodyAsBytes(),
                ctx.contentType(),
                origin(ctx),
                null
            )
        );
    }

    private void login(Context ctx) throws IOException, InterruptedException {
        if (tooManyAttempts(ctx)) {
            return;
        }
        var response = auth.send(
            "POST",
            "/login",
            ctx.bodyAsBytes(),
            ctx.contentType(),
            origin(ctx),
            null
        );

        // whatever happens next, the cookie the client came with stops being valid
        endSession(ctx);
        if (response.statusCode() != 200) {
            clearCookie(ctx);
            ctx.status(401).json(Map.of("error", "login failed"));
            return;
        }

        var reply = JSON.readTree(response.body());
        String userId = reply.path("userId").asText();
        if (userId.isEmpty()) {
            throw new IOException(
                "Incomplete login reply from the Auth server"
            );
        }
        var tokens = tokens(reply);
        String role = tokens.role();

        String id = sessions.create(
            userId,
            role,
            tokens.accessToken(),
            tokens.accessLifetime(),
            tokens.refreshToken()
        );
        ctx.header("Set-Cookie", COOKIE + "=" + id + COOKIE_ATTRIBUTES);
        Debug.log(
            "employee-ui-server",
            "session CREATED for " +
                role +
                " " +
                userId +
                ", cookie " +
                Debug.shorten(id) +
                " (only its hash is stored; tokens stay on the server)"
        );
        ctx.json(Map.of("userId", userId, "role", role));
    }

    /** Uses the connection's address, which the client cannot choose with a header. */
    private boolean tooManyAttempts(Context ctx) {
        if (loginAttempts.allow(ctx.ip())) {
            return false;
        }
        ctx.status(429).json(Map.of("error", "too many attempts"));
        return true;
    }

    private void logout(Context ctx) throws InterruptedException {
        endSession(ctx);
        Debug.log(
            "employee-ui-server",
            "session REVOKED, cookie " + Debug.shorten(ctx.cookie(COOKIE))
        );
        clearCookie(ctx);
        ctx.status(204);
    }

    /** Ends the session here, which is immediate, and then its refresh token in the Auth server. */
    private void endSession(Context ctx) throws InterruptedException {
        var session = sessions.revoke(ctx.cookie(COOKIE));
        if (session.isPresent()) {
            try {
                auth.send(
                    "POST",
                    "/logout",
                    refreshBody(session.get().refreshToken()),
                    "application/json",
                    origin(ctx),
                    null
                );
            } catch (IOException e) {
                // the token was only held here, and it expires on its own
                System.err.println(
                    "Could not revoke a refresh token in the Auth server: " + e
                );
            }
        }
    }

    private Optional<SessionStore.Tokens> refresh(
        String refreshToken,
        String clientOrigin
    ) throws IOException, InterruptedException {
        var response = auth.send(
            "POST",
            "/refresh",
            refreshBody(refreshToken),
            "application/json",
            clientOrigin,
            null
        );
        if (response.statusCode() == 401) {
            return Optional.empty();
        }
        if (response.statusCode() != 200) {
            throw new IOException(
                "The Auth server answered " +
                    response.statusCode() +
                    " to a refresh"
            );
        }
        return Optional.of(tokens(JSON.readTree(response.body())));
    }

    private static byte[] refreshBody(String refreshToken) throws IOException {
        return JSON.writeValueAsBytes(Map.of("refreshToken", refreshToken));
    }

    private static SessionStore.Tokens tokens(
        JsonNode reply
    ) throws IOException {
        var tokens = new SessionStore.Tokens(
            reply.path("role").asText(),
            reply.path("accessToken").asText(),
            Duration.ofSeconds(reply.path("accessExpiresIn").asLong()),
            reply.path("refreshToken").asText()
        );
        if (
            tokens.role().isEmpty() ||
            tokens.accessToken().isEmpty() ||
            tokens.refreshToken().isEmpty() ||
            !tokens.accessLifetime().isPositive()
        ) {
            throw new IOException("Incomplete reply from the Auth server");
        }
        return tokens;
    }

    /**
     * A manager's command to the Auth server (disable or enable an account, revoke a certificate). The Auth server
     * checks the manager's token and their signature again. When an account is disabled, or a certificate someone
     * logged in with is revoked, those sessions end here at once, since every request goes through this server.
     */
    private void toAuth(Context ctx, String authPath)
        throws IOException, InterruptedException
    {
        String clientOrigin = origin(ctx);
        var session = sessions.findWithFreshToken(ctx.cookie(COOKIE), token ->
            refresh(token, clientOrigin)
        );
        if (session.isEmpty()) {
            clearCookie(ctx);
            ctx.status(401).json(Map.of("error", "not logged in"));
            return;
        }
        if (!session.get().role().equals("manager")) {
            Debug.log(
                "employee-ui-server",
                "REFUSED: " + authPath + " is for managers only"
            );
            ctx.status(403).json(Map.of("error", "managers only"));
            return;
        }
        var response = auth.send(
            "POST",
            authPath,
            ctx.bodyAsBytes(),
            ctx.contentType(),
            clientOrigin,
            session.get().accessToken()
        );
        if (
            response.statusCode() == 200 && authPath.equals("/accounts/disable")
        ) {
            String userId = JSON.readTree(response.body())
                .path("userId")
                .asText();
            if (!userId.isEmpty()) {
                Debug.log(
                    "employee-ui-server",
                    "account " +
                        userId +
                        " disabled: " +
                        sessions.removeUser(userId) +
                        " session(s) ended"
                );
            }
        }
        if (
            response.statusCode() == 200 &&
            authPath.equals("/certificates/revoke")
        ) {
            // the Auth server names who logged in with the revoked certificate
            for (var userId : JSON.readTree(response.body()).path("userIds")) {
                Debug.log(
                    "employee-ui-server",
                    "certificate revoked, user " +
                        userId.asText() +
                        ": " +
                        sessions.removeUser(userId.asText()) +
                        " session(s) ended"
                );
            }
        }
        relay(ctx, response);
    }

    private void toCaseManager(Context ctx)
        throws IOException, InterruptedException
    {
        String clientOrigin = origin(ctx);
        var session = sessions.findWithFreshToken(ctx.cookie(COOKIE), token ->
            refresh(token, clientOrigin)
        );
        Debug.log(
            "employee-ui-server",
            "cookie " +
                Debug.shorten(ctx.cookie(COOKIE)) +
                (session.isEmpty()
                    ? ": NO valid session"
                    : ": valid session of " + session.get().role())
        );
        if (session.isEmpty()) {
            clearCookie(ctx);
            ctx.status(401).json(Map.of("error", "not logged in"));
            return;
        }
        // keep the request inside /cases: no "." or ".." segments, plain or encoded
        String path = ctx.req().getRequestURI();
        if (!path.matches("/cases(/[A-Za-z0-9_-]+)*/?")) {
            ctx.status(400).json(Map.of("error", "invalid path"));
            return;
        }
        // refused here to fail fast; the Case Manager checks the role again, from the signed token
        if (
            MANAGER_ONLY.contains(path.replaceAll("/$", "")) &&
            !session.get().role().equals("manager")
        ) {
            Debug.log(
                "employee-ui-server",
                "REFUSED: " + path + " is for managers only"
            );
            ctx.status(403).json(Map.of("error", "managers only"));
            return;
        }
        // the query string is deliberately not forwarded
        relay(
            ctx,
            cases.send(
                "POST",
                path,
                ctx.bodyAsBytes(),
                ctx.contentType(),
                origin(ctx),
                session.get().accessToken()
            )
        );
    }

    private static void relay(Context ctx, HttpResponse<byte[]> response) {
        ctx.status(response.statusCode());
        response
            .headers()
            .firstValue("Content-Type")
            .ifPresent(ctx::contentType);
        ctx.result(response.body());
    }

    private static void clearCookie(Context ctx) {
        ctx.header(
            "Set-Cookie",
            COOKIE + "=" + COOKIE_ATTRIBUTES + "; Max-Age=0"
        );
    }

    /** X-Client-Origin is only accepted over loopback; employees connect directly, so theirs is ignored. */
    private static String origin(Context ctx) throws IOException {
        String forwarded = ctx.header("X-Client-Origin");
        if (
            forwarded != null &&
            InetAddress.getByName(ctx.ip()).isLoopbackAddress()
        ) {
            return forwarded;
        }
        return ctx.ip();
    }
}
