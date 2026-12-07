package pt.tecnico.sirs.casemanagerserver;

import io.javalin.Javalin;
import pt.tecnico.sirs.common.Tls;

import java.util.Map;

public class CaseManagerServerApp {

    public static void main(String[] args) {
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "case-manager-server", "status", "ok")));
            if ("true".equals(System.getenv("MOCK"))) {
                System.err.println("WARNING: mock endpoints enabled, for local testing only");
                MockCases.register(config);
            }
        }).start();
    }
}
