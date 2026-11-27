package pt.tecnico.sirs.employeeuiserver;

import io.javalin.Javalin;
import pt.tecnico.sirs.common.Tls;

import java.util.Map;

public class EmployeeUIServerApp {

    public static void main(String[] args) {
        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "employee-ui-server", "status", "ok")));
        }).start();
    }
}
