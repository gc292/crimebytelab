package pt.tecnico.sirs.authserver;

import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import pt.tecnico.sirs.common.StatementVerifier;
import pt.tecnico.sirs.common.Tls;

/**
 * Logs users in and issues their tokens: a short-lived access token (JWT) and a refresh token to get the
 * next one. Only the Employee UI server may ask. Accounts and refresh tokens are in memory, so a restart ends
 * every session; which accounts are disabled and which certificates are revoked is kept in a file
 * (see {@link AuthState}) and survives it.
 *
 * A login proves two things: the password, and a signature with the employee's own key (certificate of the
 * Employee CA). First the user asks for a nonce, then signs it together with a nonce of their own and the
 * server's name, and sends the signature with the password; a recorded login is useless, because its nonce
 * was used up.
 *
 * POST /challenge {"username"}
 * POST /login {"username", "password", "serverNonce", "clientNonce", "statement", "signature", "certificate"}
 * POST /refresh {"refreshToken"}, POST /logout {"refreshToken"}
 * For managers, with their access token and a signed statement (statement, signature, certificate):
 * POST /accounts/disable {"userId"}, POST /accounts/enable {"userId"}, POST /certificates/revoke {"serial"}.
 * And, with the access token of a manager only, to read: POST /accounts/list {}.
 */
public class AuthServerApp {

    private static final String ALLOWED_CLIENT =
        "CN=employee-ui-server,O=CrimeByteLab";
    private static final String SERVER_NAME = "auth-server";
    private static final ObjectMapper JSON = new ObjectMapper();
    // as long as the longest session of the UI server
    private static final Duration SESSION_LIFETIME = Duration.ofHours(8);

    private final AuthState state = AuthState.fromEnvironment();
    private final UserStore users = new UserStore(Clock.systemUTC(), state);
    private final RefreshTokens refreshTokens = new RefreshTokens(
        Clock.systemUTC(),
        SESSION_LIFETIME
    );
    private final TokenIssuer accessTokens = new TokenIssuer();
    private final Challenges challenges = new Challenges(Clock.systemUTC());
    private final UsedNonces usedNonces = new UsedNonces(Clock.systemUTC());
    private final StatementVerifier signatures =
        StatementVerifier.fromEnvironment();

    public static void main(String[] args) {
        var app = new AuthServerApp();
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx ->
                ctx.json(Map.of("service", "auth-server", "status", "ok"))
            );
            config.routes.post("/challenge", ctx ->
                app.fromUiServer(ctx, app::challenge)
            );
            config.routes.post("/login", ctx ->
                app.fromUiServer(ctx, app::login)
            );
            config.routes.post("/refresh", ctx ->
                app.fromUiServer(ctx, app::refresh)
            );
            config.routes.post("/logout", ctx ->
                app.fromUiServer(ctx, app::logout)
            );
            config.routes.post("/accounts/list", ctx ->
                app.fromUiServer(ctx, app::listAccounts)
            );
            config.routes.post("/accounts/disable", ctx ->
                app.fromUiServer(ctx, app::disableAccount)
            );
            config.routes.post("/accounts/enable", ctx ->
                app.fromUiServer(ctx, app::enableAccount)
            );
            config.routes.post("/certificates/revoke", ctx ->
                app.fromUiServer(ctx, app::revokeCertificate)
            );
        }).start();
    }

    private interface Request {
        void handle(Context ctx, JsonNode body);
    }

    /** mTLS accepts every certificate of the Infra CA, so the caller is checked here too. */
    private void fromUiServer(Context ctx, Request request) {
        var chain = (X509Certificate[]) ctx
            .req()
            .getAttribute("jakarta.servlet.request.X509Certificate");
        if (
            chain == null ||
            !chain[0].getSubjectX500Principal().getName().equals(ALLOWED_CLIENT)
        ) {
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

    // ------------------------------------------------------------------- login

    /** A nonce for this user name. The same answer for every name, so it does not tell which accounts exist. */
    private void challenge(Context ctx, JsonNode body) {
        String username = body.path("username").asText("");
        String nonce =
            username.isBlank() || username.length() > 64
                ? null
                : challenges.issue(username);
        if (nonce == null) {
            ctx.status(400).json(Map.of("error", "no challenge available"));
            return;
        }
        ctx.json(
            Map.of(
                "server",
                SERVER_NAME,
                "serverNonce",
                nonce,
                "expiresIn",
                Challenges.LIFETIME.toSeconds()
            )
        );
    }

    private void login(Context ctx, JsonNode body) {
        String username = body.path("username").asText("");
        String password = body.path("password").asText("");
        String serverNonce = body.path("serverNonce").asText("");
        String clientNonce = body.path("clientNonce").asText("");

        // The nonce is used up whatever follows. Without a valid one the password is not even tried (a name
        // that no account has makes the check take as long, without counting against anyone).
        boolean challenged = challenges.consume(serverNonce, username);
        var user = users.authenticate(
            challenged ? username : "\u0000",
            password
        );

        String failure = null;
        String serial = null; // of the certificate this login is bound to
        if (!challenged) {
            failure = "no_challenge";
        } else if (user.isEmpty()) {
            failure = "password";
        } else if (!clientNonce.matches("[0-9a-f]{32}")) {
            failure = "client_nonce";
        } else {
            try {
                var signed = signatures.verify(
                    text(body, "statement"),
                    text(body, "signature"),
                    text(body, "certificate"),
                    "login",
                    UUID.fromString(user.get().id()),
                    Map.of(
                        "server",
                        SERVER_NAME,
                        "server_nonce",
                        serverNonce,
                        "client_nonce",
                        clientNonce
                    ),
                    Instant.now()
                );
                serial = StatementVerifier.serialOf(signed.certificate());
                if (state.isRevoked(serial)) {
                    failure = "certificate_revoked";
                }
            } catch (StatementVerifier.Rejected e) {
                failure = "signature";
            }
        }
        if (failure == null && serial != null) {
            try {
                state.seen(user.get().id(), serial); // so that a manager can find the serial to revoke
            } catch (IOException e) {
                System.err.println("Cannot save the state: " + e); // the login itself is not at fault
            }
        }
        // one answer for every failure, so it does not tell which part was wrong
        if (failure != null) {
            log(ctx, "login_fail_" + failure, username);
            ctx.status(401).json(Map.of("error", "login failed"));
            return;
        }
        log(ctx, "login_ok", user.get().username());
        reply(ctx, user.get(), refreshTokens.start(user.get(), serial), "pwd", "cert");
    }

    private void refresh(Context ctx, JsonNode body) {
        var rotated = refreshTokens.rotate(
            body.path("refreshToken").asText("")
        );
        if (rotated.isEmpty()) {
            log(ctx, "refresh_refused", "?");
            ctx.status(401).json(Map.of("error", "invalid refresh token"));
            return;
        }
        if (users.isDisabled(rotated.get().user().id())) {
            // disabled after this login began: the next token is not issued
            refreshTokens.revokeUser(rotated.get().user().id());
            log(
                ctx,
                "refresh_refused_disabled",
                rotated.get().user().username()
            );
            ctx.status(401).json(Map.of("error", "invalid refresh token"));
            return;
        }
        log(ctx, "refresh", rotated.get().user().username());
        reply(ctx, rotated.get().user(), rotated.get().token(), "pwd", "cert");
    }

    private void logout(Context ctx, JsonNode body) {
        refreshTokens
            .revoke(body.path("refreshToken").asText(""))
            .ifPresent(user -> log(ctx, "logout", user.username()));
        ctx.status(204);
    }

    private void reply(
        Context ctx,
        UserStore.User user,
        String refreshToken,
        String... amr
    ) {
        ctx.json(
            Map.of(
                "userId",
                user.id(),
                "role",
                user.role(),
                "accessToken",
                accessTokens.issue(user.id(), user.role(), amr),
                "accessExpiresIn",
                accessTokens.lifetime.toSeconds(),
                "refreshToken",
                refreshToken
            )
        );
    }

    // ------------------------------------------------------- manager commands

    /** What a manager's command needs, once it has been checked. */
    private record Manager(
        DecodedJWT token,
        StatementVerifier.Verified signed
    ) {}

    /**
     * A command only a manager may give, and only signed: the access token says who asks and that they are a
     * manager, and the signed statement says exactly what they ask for. Returns null after answering the refusal.
     */
    private Manager managerCommand(
        Context ctx,
        JsonNode body,
        String action,
        Map<String, String> expected
    ) {
        var token = accessTokens.verify(ctx.header("Authorization"));
        if (token.isEmpty()) {
            ctx.status(401).json(Map.of("error", "invalid token"));
            return null;
        }
        if (!"manager".equals(token.get().getClaim("role").asString())) {
            log(ctx, action + "_refused_not_manager", token.get().getSubject());
            ctx.status(403).json(Map.of("error", "managers only"));
            return null;
        }
        try {
            var signed = signatures.verify(
                text(body, "statement"),
                text(body, "signature"),
                text(body, "certificate"),
                action,
                UUID.fromString(token.get().getSubject()),
                expected,
                Instant.now()
            );
            if (
                state.isRevoked(
                    StatementVerifier.serialOf(signed.certificate())
                )
            ) {
                throw new StatementVerifier.Rejected(
                    403,
                    "this certificate has been revoked"
                );
            }
            if (!usedNonces.firstUse(signed.nonce())) {
                throw new StatementVerifier.Rejected(
                    409,
                    "this signed statement has already been used"
                );
            }
            return new Manager(token.get(), signed);
        } catch (StatementVerifier.Rejected e) {
            log(ctx, action + "_refused", token.get().getSubject());
            ctx.status(e.status()).json(Map.of("error", e.getMessage()));
            return null;
        }
    }

    /** The accounts, with whether each is disabled. Managers only; only reading, so no signature is needed. */
    private void listAccounts(Context ctx, JsonNode body) {
        var token = accessTokens.verify(ctx.header("Authorization"));
        if (token.isEmpty()) {
            ctx.status(401).json(Map.of("error", "invalid token"));
            return;
        }
        if (!"manager".equals(token.get().getClaim("role").asString())) {
            log(ctx, "account_list_refused_not_manager", token.get().getSubject());
            ctx.status(403).json(Map.of("error", "managers only"));
            return;
        }
        log(ctx, "account_list_by_" + token.get().getSubject(), "-");
        ctx.json(
            Map.of(
                "accounts",
                users
                    .all()
                    .stream()
                    .map(user ->
                        Map.of(
                            "userId",
                            user.id(),
                            "username",
                            user.username(),
                            "role",
                            user.role(),
                            "disabled",
                            users.isDisabled(user.id()),
                            "certificates",
                            state
                                .serialsOf(user.id())
                                .stream()
                                .map(serial ->
                                    Map.of(
                                        "serial",
                                        serial,
                                        "revoked",
                                        state.isRevoked(serial)
                                    )
                                )
                                .toList()
                        )
                    )
                    .toList()
            )
        );
    }

    private void disableAccount(Context ctx, JsonNode body) {
        changeAccount(ctx, body, "account_disable", true);
    }

    private void enableAccount(Context ctx, JsonNode body) {
        changeAccount(ctx, body, "account_enable", false);
    }

    private void changeAccount(
        Context ctx,
        JsonNode body,
        String action,
        boolean disable
    ) {
        String userId = body.path("userId").asText("");
        try {
            UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            ctx.status(400).json(
                Map.of("error", "userId must be a user id (UUID)")
            );
            return;
        }
        var manager = managerCommand(ctx, body, action, Map.of("user", userId));
        if (manager == null) {
            return;
        }
        if (users.findById(userId).isEmpty()) {
            ctx.status(404).json(Map.of("error", "no such account"));
            return;
        }
        if (disable && userId.equals(manager.token().getSubject())) {
            // nobody could undo it
            ctx.status(400).json(
                Map.of("error", "a manager cannot disable their own account")
            );
            return;
        }
        try {
            state.setDisabled(userId, disable);
        } catch (IOException e) {
            System.err.println("Cannot save the state: " + e);
            ctx.status(500).json(Map.of("error", "internal error"));
            return;
        }
        if (disable) {
            // every login of this user ends now; an access token still lasts until it expires
            refreshTokens.revokeUser(userId);
        }
        log(ctx, action + "_by_" + manager.token().getSubject(), userId);
        ctx.json(Map.of("userId", userId, "disabled", disable));
    }

    private void revokeCertificate(Context ctx, JsonNode body) {
        String serial = body.path("serial").asText("");
        if (!serial.matches("[0-9a-f]{1,64}")) {
            ctx.status(400).json(
                Map.of(
                    "error",
                    "serial must be lower-case hexadecimal, without leading zeros"
                )
            );
            return;
        }
        var manager = managerCommand(
            ctx,
            body,
            "certificate_revocation",
            Map.of("serial", serial)
        );
        if (manager == null) {
            return;
        }
        boolean added;
        try {
            added = state.revoke(serial);
        } catch (IOException e) {
            System.err.println("Cannot save the state: " + e);
            ctx.status(500).json(Map.of("error", "internal error"));
            return;
        }
        // the key may be in someone else's hands: every login made with it ends now, and the UI server ends
        // those users' sessions (an access token already issued still lasts until it expires)
        var endedUsers = refreshTokens.revokeSerial(serial);
        log(
            ctx,
            "certificate_revoked_by_" + manager.token().getSubject(),
            serial
        );
        ctx.json(
            Map.of(
                "serial",
                serial,
                "revoked",
                true,
                "alreadyRevoked",
                !added,
                "userIds",
                endedUsers
            )
        );
    }

    private static String text(JsonNode body, String name) {
        var value = body.path(name);
        return value.isTextual() ? value.asText() : null;
    }

    /** Authentication events. The username is as typed, so it is cleaned before printing. */
    private static void log(Context ctx, String event, String username) {
        String name = username.replaceAll("[^A-Za-z0-9._?-]", "_");
        String origin = String.valueOf(
            ctx.header("X-Client-Origin")
        ).replaceAll("[^0-9A-Fa-f.:\\[\\]]", "_");
        System.out.println(
            "AUTH " +
                Instant.now() +
                " " +
                event +
                " user=" +
                name.substring(0, Math.min(64, name.length())) +
                " origin=" +
                origin
        );
    }
}
