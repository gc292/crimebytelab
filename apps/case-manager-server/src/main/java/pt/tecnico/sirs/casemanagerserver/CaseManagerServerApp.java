package pt.tecnico.sirs.casemanagerserver;

import io.javalin.Javalin;
import io.javalin.config.SizeUnit;
import pt.tecnico.sirs.common.Tls;

import java.util.Map;

/**
 * Cases, their assignments and evidence. Every /cases request needs an access token of the
 * Auth server. Settings, besides those of {@link Tls}: see {@link Database},
 * {@link EvidenceStore} and {@link KeyVaultClient}.
 */
public class CaseManagerServerApp {

    public static void main(String[] args) {
        var cases = new Cases(new TokenVerifier(), Database.fromEnvironment(),
                EvidenceStore.fromEnvironment(), KeyVaultClient.fromEnvironment());
        Javalin.create(config -> {
            Tls.listen(config);
            // keeps uploads (at most 1 MB through the UI server) out of plaintext temporary files
            config.jetty.multipartConfig.maxInMemoryFileSize(2, SizeUnit.MB);
            config.routes.get("/health", ctx -> ctx.json(Map.of("service", "case-manager-server", "status", "ok")));
            cases.register(config);
        }).start();
    }
}
