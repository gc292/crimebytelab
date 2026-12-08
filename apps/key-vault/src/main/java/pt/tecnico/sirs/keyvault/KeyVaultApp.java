package pt.tecnico.sirs.keyvault;

import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Tls;

/**
 * Keeps the key-encryption key (KEK), which never leaves this machine, and wraps and unwraps
 * data keys (DEKs) with it, using AES Key Wrap (RFC 3394). Nothing else is stored.
 * Only the Case Manager may ask. KEK_FILE overrides the file of the KEK (TLS_DIR/kek.bin).
 */
public class KeyVaultApp {

    private static final String ALLOWED_CLIENT =
        "CN=case-manager-server,O=CrimeByteLab";
    private static final int KEY_BYTES = 32; // AES-256
    private static final int WRAPPED_BYTES = 40; // a key plus the 8-byte integrity check

    private record WrapRequest(String dek) {}

    private record UnwrapRequest(String wrappedDek) {}

    private final SecretKey kek;

    private KeyVaultApp(SecretKey kek) {
        this.kek = kek;
    }

    public static void main(String[] args) throws IOException {
        var env = System.getenv();
        Path file = env.containsKey("KEK_FILE")
            ? Path.of(env.get("KEK_FILE"))
            : Path.of(
                  env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls"),
                  "kek.bin"
              );
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                file + " must hold " + KEY_BYTES + " bytes"
            );
        }
        var app = new KeyVaultApp(new SecretKeySpec(bytes, "AES"));

        Javalin.create(config -> {
            Tls.listen(config);
            config.routes.get("/health", ctx ->
                ctx.json(Map.of("service", "key-vault", "status", "ok"))
            );
            config.routes.post("/wrap", app::wrap);
            config.routes.post("/unwrap", app::unwrap);
        }).start();
    }

    private void wrap(Context ctx) throws GeneralSecurityException {
        if (!allowed(ctx)) {
            return;
        }
        byte[] dek = decode(
            ctx.bodyAsClass(WrapRequest.class).dek(),
            KEY_BYTES
        );
        if (dek == null) {
            ctx.status(400).json(
                Map.of("error", "dek must be " + KEY_BYTES + " bytes in base64")
            );
            return;
        }
        var cipher = Cipher.getInstance("AESWrap");
        cipher.init(Cipher.WRAP_MODE, kek);
        byte[] wrapped = cipher.wrap(new SecretKeySpec(dek, "AES"));
        Debug.log("key-vault", "DEK wrapped with the KEK");
        ctx.json(
            Map.of("wrappedDek", Base64.getEncoder().encodeToString(wrapped))
        );
    }

    private void unwrap(Context ctx) throws GeneralSecurityException {
        if (!allowed(ctx)) {
            return;
        }
        byte[] wrapped = decode(
            ctx.bodyAsClass(UnwrapRequest.class).wrappedDek(),
            WRAPPED_BYTES
        );
        if (wrapped == null) {
            ctx.status(400).json(
                Map.of(
                    "error",
                    "wrappedDek must be " + WRAPPED_BYTES + " bytes in base64"
                )
            );
            return;
        }
        var cipher = Cipher.getInstance("AESWrap");
        cipher.init(Cipher.UNWRAP_MODE, kek);
        try {
            byte[] dek = cipher
                .unwrap(wrapped, "AES", Cipher.SECRET_KEY)
                .getEncoded();
            Debug.log("key-vault", "DEK unwrapped");
            ctx.json(Map.of("dek", Base64.getEncoder().encodeToString(dek)));
        } catch (GeneralSecurityException e) {
            Debug.log(
                "key-vault",
                "REFUSED: wrapped DEK was altered or made with another KEK"
            );
            ctx.status(400).json(Map.of("error", "cannot unwrap"));
        }
    }

    /** mTLS accepts every certificate of the Infra CA, so the caller is checked here too. */
    private static boolean allowed(Context ctx) {
        var chain = (X509Certificate[]) ctx
            .req()
            .getAttribute("jakarta.servlet.request.X509Certificate");
        if (
            chain != null &&
            chain[0].getSubjectX500Principal().getName().equals(ALLOWED_CLIENT)
        ) {
            return true;
        }
        Debug.log("key-vault", "REFUSED: caller is not the Case Manager");
        ctx.status(403).json(Map.of("error", "not allowed"));
        return false;
    }

    private static byte[] decode(String base64, int length) {
        if (base64 == null) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            return bytes.length == length ? bytes : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
