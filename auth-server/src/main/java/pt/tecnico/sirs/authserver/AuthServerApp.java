package pt.tecnico.sirs.authserver;

import io.javalin.Javalin;

import java.util.Map;

public class AuthServerApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8085"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "auth-server", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
