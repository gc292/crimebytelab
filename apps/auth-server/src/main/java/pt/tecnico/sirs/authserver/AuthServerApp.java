package pt.tecnico.sirs.authserver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import pt.tecnico.sirs.common.Tls;

import java.io.IOException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Logs users in with their password and issues their tokens: a short-lived access token (JWT)
 * and a refresh token to get the next one. Only the Employee UI server may ask.
 * Accounts and refresh tokens are in memory, so a restart ends every session.
 *
 * POST /login {"username", "password"}, POST /refresh {"refreshToken"},
 * POST /logout {"refreshToken"}.
 */
public class AuthServerApp {

    private static final String ALLOWED_CLIENT = "CN=employee-ui-server,O=CrimeByteLab";
    private static final ObjectMapper JSON = new ObjectMapper();
    // as long as the longest session of the UI server
    private static final Duration SESSION_LIFETIME = Duration.ofHours(8);

    private final UserStore users = new UserStore(Clock.systemUTC());
    private final RefreshTokens refreshTokens = new RefreshTokens(Clock.systemUTC(), SESSION_LIFETIME);
    private final TokenIssuer accessTokens = new TokenIssuer();

    public static void main(String[] args) {
        var app = new AuthServerApp();
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "auth-server", "status", "ok")));
            config.routes.post("/login", ctx -> app.fromUiServer(ctx, app::login));
            config.routes.post("/refresh", ctx -> app.fromUiServer(ctx, app::refresh));
            config.routes.post("/logout", ctx -> app.fromUiServer(ctx, app::logout));
        }).start();
    }

    private interface Request {
        void handle(Context ctx, JsonNode body);
    }

    /** mTLS accepts every certificate of the Infra CA, so the caller is checked here too. */
    private void fromUiServer(Context ctx, Request request) {
        var chain = (X509Certificate[]) ctx.req().getAttribute("jakarta.servlet.request.X509Certificate");
        if (chain == null || !chain[0].getSubjectX500Principal().getName().equals(ALLOWED_CLIENT)) {
            ctx.status(403).json(Map.of("error", "not allowed"));
            return;
        }
        JsonNode body;
        try {
            body = JSON.readTree(ctx.bodyAsBytes());
        } catch (IOException e) {
            ctx.status(400).json(Map.of("error", "the body must be JSON"));
            return;
        }
        request.handle(ctx, body);
    }

    private void login(Context ctx, JsonNode body) {
        String username = body.path("username").asText("");
        var user = users.authenticate(username, body.path("password").asText(""));
        // one answer for every failure, so it does not tell which accounts exist
        if (user.isEmpty()) {
            log(ctx, "login_fail", username);
            ctx.status(401).json(Map.of("error", "login failed"));
            return;
        }
        log(ctx, "login_ok", user.get().username());
        reply(ctx, user.get(), refreshTokens.start(user.get()));
    }

    private void refresh(Context ctx, JsonNode body) {
        var rotated = refreshTokens.rotate(body.path("refreshToken").asText(""));
        if (rotated.isEmpty()) {
            log(ctx, "refresh_refused", "?");
            ctx.status(401).json(Map.of("error", "invalid refresh token"));
            return;
        }
        log(ctx, "refresh", rotated.get().user().username());
        reply(ctx, rotated.get().user(), rotated.get().token());
    }

    private void logout(Context ctx, JsonNode body) {
        refreshTokens.revoke(body.path("refreshToken").asText(""))
                .ifPresent(user -> log(ctx, "logout", user.username()));
        ctx.status(204);
    }

    private void reply(Context ctx, UserStore.User user, String refreshToken) {
        ctx.json(Map.of(
                "userId", user.id(),
                "role", user.role(),
                "accessToken", accessTokens.issue(user.id(), user.role()),
                "accessExpiresIn", accessTokens.lifetime.toSeconds(),
                "refreshToken", refreshToken));
    }

    /** Authentication events. The username is as typed, so it is cleaned before printing. */
    private static void log(Context ctx, String event, String username) {
        String name = username.replaceAll("[^A-Za-z0-9._?-]", "_");
        String origin = String.valueOf(ctx.header("X-Client-Origin")).replaceAll("[^0-9A-Fa-f.:\\[\\]]", "_");
        System.out.println("AUTH " + Instant.now() + " " + event + " user="
                + name.substring(0, Math.min(64, name.length())) + " origin=" + origin);
    }
}
