package pt.tecnico.sirs.sessiondatabase;

import io.javalin.Javalin;

import java.util.Map;

public class SessionDatabaseApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8083"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "session-database", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
