package pt.tecnico.sirs.casemanagerserver;

import io.javalin.Javalin;

import java.util.Map;

public class CaseManagerServerApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8086"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "case-manager-server", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
