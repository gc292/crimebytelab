package pt.tecnico.sirs.employee;

import io.javalin.Javalin;

import java.util.Map;

public class EmployeeApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8081"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "employee", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
