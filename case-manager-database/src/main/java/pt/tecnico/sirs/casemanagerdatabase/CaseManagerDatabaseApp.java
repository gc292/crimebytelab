package pt.tecnico.sirs.casemanagerdatabase;

import io.javalin.Javalin;

import java.util.Map;

public class CaseManagerDatabaseApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8088"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "case-manager-database", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
