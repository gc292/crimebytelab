package pt.tecnico.sirs.casemanagerserver;

import com.auth0.jwt.interfaces.DecodedJWT;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;

import java.util.Map;
import java.util.Optional;

/**
 * FOR LOCAL TESTING ONLY, enabled by MOCK=true: nothing is stored and answers echo what
 * arrived. The access token is really verified.
 */
final class MockCases {

    private static TokenVerifier tokens;

    private MockCases() {
    }

    static void register(JavalinConfig config) {
        tokens = new TokenVerifier();
        config.routes.post("/cases/read", ctx -> {
            if (loggedIn(ctx)) {
                reply(ctx, "read", ctx.bodyAsClass(Map.class));
            }
        });
        config.routes.post("/cases/evidence", ctx -> {
            if (!loggedIn(ctx)) {
                return;
            }
            String caseId = ctx.formParam("caseId");
            var file = ctx.uploadedFile("file");
            if (caseId == null || file == null) {
                ctx.status(400).json(Map.of("error", "caseId and file are required"));
                return;
            }
            reply(ctx, "evidence", Map.of("caseId", caseId, "file", file.filename(), "bytes", file.size()));
        });
        config.routes.post("/cases", ctx -> managerOnly(ctx, "create"));
        config.routes.post("/cases/assign", ctx -> managerOnly(ctx, "assign"));
        config.routes.post("/cases/remove", ctx -> managerOnly(ctx, "remove"));
    }

    private static void managerOnly(Context ctx, String action) {
        var token = authenticate(ctx);
        if (token.isEmpty()) {
            return;
        }
        if (!"manager".equals(token.get().getClaim("role").asString())) {
            ctx.status(403).json(Map.of("error", "managers only"));
            return;
        }
        reply(ctx, action, ctx.bodyAsClass(Map.class));
    }

    private static boolean loggedIn(Context ctx) {
        return authenticate(ctx).isPresent();
    }

    private static Optional<DecodedJWT> authenticate(Context ctx) {
        var token = tokens.verify(ctx.header("Authorization"));
        if (token.isEmpty()) {
            ctx.status(401).json(Map.of("error", "invalid token"));
        }
        return token;
    }

    private static void reply(Context ctx, String action, Map<?, ?> received) {
        ctx.json(Map.of("mock", true, "action", action, "received", received));
    }
}
