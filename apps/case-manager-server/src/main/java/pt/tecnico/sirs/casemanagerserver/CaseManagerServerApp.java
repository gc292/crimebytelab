package pt.tecnico.sirs.casemanagerserver;

import io.javalin.Javalin;
import io.javalin.config.SizeUnit;
import java.util.Map;
import pt.tecnico.sirs.common.Limits;
import pt.tecnico.sirs.common.Tls;

/**
 * Cases, their assignments and evidence. Every /cases request needs an access token of the
 * Auth server. Settings, besides those of {@link Tls}: see {@link Database},
 * {@link EvidenceStore} and {@link KeyVaultClient}.
 */
public class CaseManagerServerApp {

    public static void main(String[] args) {
        var cases = new Cases(
            new TokenVerifier(),
            Database.fromEnvironment(),
            EvidenceStore.fromEnvironment(),
            KeyVaultClient.fromEnvironment(),
            EvidenceMac.fromEnvironment(),
            SignedActions.fromEnvironment()
        );
        Javalin.create(config -> {
            Tls.listen(config);
            // The whole upload stays in memory, so it never reaches a plaintext temporary file. The limit is
            // the same as the UI server's (MAX_UPLOAD_MB); the request also carries the form fields.
            config.http.maxRequestSize = Limits.maxRequestBytes();
            config.jetty.multipartConfig.maxFileSize(
                Limits.maxUploadBytes(),
                SizeUnit.BYTES
            );
            config.jetty.multipartConfig.maxTotalRequestSize(
                Limits.maxRequestBytes(),
                SizeUnit.BYTES
            );
            config.jetty.multipartConfig.maxInMemoryFileSize(
                (int) Limits.maxRequestBytes(),
                SizeUnit.BYTES
            );
            config.routes.get("/health", ctx ->
                ctx.json(
                    Map.of("service", "case-manager-server", "status", "ok")
                )
            );
            cases.register(config);
        }).start();
    }
}
