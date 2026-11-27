package pt.tecnico.sirs.authdatabase;

import io.javalin.Javalin;

import java.util.Map;

public class AuthDatabaseApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8087"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "auth-database", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
