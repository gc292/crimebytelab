package pt.tecnico.sirs.employee;

import io.javalin.Javalin;
import pt.tecnico.sirs.common.Tls;

import java.util.Map;

public class EmployeeApp {

    public static void main(String[] args) {
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "employee", "status", "ok")));
        }).start();
    }
}
