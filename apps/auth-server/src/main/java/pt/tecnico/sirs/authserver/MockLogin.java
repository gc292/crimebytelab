package pt.tecnico.sirs.authserver;

import io.javalin.config.JavalinConfig;

import java.util.Map;

/**
 * FOR LOCAL TESTING ONLY, enabled by MOCK=true: a fixed password and a fake refresh token.
 * The access token is really signed.
 * Users and ids are those of the auth database seed.
 */
final class MockLogin {

    private static final String PASSWORD = "test";

    private record User(String id, String role) { }

    private static final Map<String, User> USERS = Map.of(
            "bob", new User("22222222-2222-4222-8222-222222222222", "manager"),
            "charlie", new User("33333333-3333-4333-8333-333333333333", "examiner"));

    private record Login(String username, String password) { }

    private MockLogin() {
    }

    static void register(JavalinConfig config) {
        var tokens = new TokenIssuer();
        config.routes.post("/login", ctx -> {
            var login = ctx.bodyAsClass(Login.class);
            var user = login.username() == null ? null : USERS.get(login.username());
            if (user == null || !PASSWORD.equals(login.password())) {
                ctx.status(401).json(Map.of("error", "login failed"));
                return;
            }
            ctx.json(Map.of(
                    "userId", user.id(),
                    "role", user.role(),
                    "accessToken", tokens.issue(user.id(), user.role()),
                    "accessExpiresIn", tokens.lifetime.toSeconds(),
                    "refreshToken", "mock-refresh"));
        });
    }
}
