package pt.tecnico.sirs.authserver;

import io.javalin.Javalin;
import pt.tecnico.sirs.common.Tls;

import java.util.Map;

public class AuthServerApp {

    public static void main(String[] args) {
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "auth-server", "status", "ok")));
            if ("true".equals(System.getenv("MOCK"))) {
                System.err.println("WARNING: mock endpoints enabled, for local testing only");
                MockLogin.register(config);
            }
        }).start();
    }
}
