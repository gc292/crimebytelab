package pt.tecnico.sirs.internalfirewall;

import io.javalin.Javalin;

import java.util.Map;

public class InternalFirewallApp {

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8084"));

        Javalin.create(config -> {
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "internal-firewall", "status", "ok")));
        }).start("0.0.0.0", port);
    }
}
