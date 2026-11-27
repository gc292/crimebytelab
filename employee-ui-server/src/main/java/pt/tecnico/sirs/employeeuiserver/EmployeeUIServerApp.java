package pt.tecnico.sirs.employeeuiserver;

import io.javalin.Javalin;

import java.util.Map;

public class EmployeeUIServerApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8082"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "employee-ui-server", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
