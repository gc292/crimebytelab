package pt.tecnico.sirs.employeecli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Signs the actions that the Case Manager requires to be signed, with the employee's own key. The key
 * and its certificate (issued by the Employee CA) are in a PKCS12 file: SIGNING_P12 (default
 * ~/signing.p12), opened with SIGNING_PASSWORD or a password asked for. The key never leaves this program.
 * For a test on one machine with several users, SIGNING_DIR names a folder with one sub-folder per user id
 * (signing.p12 and signing.env), as `make pki` makes in pki/employees: the files of the logged-in user are used.
 *
 * A statement is text: a header, then one "name=value" per line. The signature covers exactly its bytes.
 */
final class Signer {

    static final String HEADER = "CBL-SIGNED-ACTION-1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PrivateKey key;
    private final X509Certificate certificate;
    private final String userId;

    private Signer(PrivateKey key, X509Certificate certificate, String userId) {
        this.key = key;
        this.certificate = certificate;
        this.userId = userId;
    }

    /**
     * The key file of the user who logs in as {@code username}: SIGNING_P12, else, in the SIGNING_DIR test setup,
     * the sub-folder of the user id that names.txt gives for that name, else ~/signing.p12.
     */
    static Path defaultFile(String username) throws IOException {
        String file = System.getenv("SIGNING_P12");
        if (file != null) {
            return Path.of(file);
        }
        String dir = System.getenv("SIGNING_DIR");
        if (dir == null) {
            return Path.of(System.getProperty("user.home"), "signing.p12");
        }
        return Path.of(dir, idInDirectory(dir, username), "signing.p12");
    }

    private static String idInDirectory(
        String dir,
        String username
    ) throws IOException {
        Path names = Path.of(dir, "names.txt");
        if (Files.isRegularFile(names)) {
            for (String line : Files.readAllLines(names)) {
                String[] parts = line.strip().split("\\s+");
                if (parts.length == 2 && parts[0].equalsIgnoreCase(username)) {
                    return parts[1];
                }
            }
        }
        throw new IOException("No signing key for " + username + " in " + dir);
    }

    /** The password in signing.env next to the key, for the SIGNING_DIR test setup; null if there is none. */
    static String passwordFromDirectory(String username) throws IOException {
        String dir = System.getenv("SIGNING_DIR");
        Path env =
            dir == null || System.getenv("SIGNING_P12") != null
                ? null
                : Path.of(dir, idInDirectory(dir, username), "signing.env");
        if (env == null || !Files.isRegularFile(env)) {
            return null;
        }
        for (String line : Files.readAllLines(env)) {
            if (line.startsWith("SIGNING_PASSWORD=")) {
                return line.substring("SIGNING_PASSWORD=".length()).strip();
            }
        }
        return null;
    }

    /**
     * Opens the key store. The user id is the name in its certificate; if {@code expectedUserId} is given,
     * the certificate must be that user's.
     */
    static Signer load(Path file, char[] password, String expectedUserId)
        throws IOException, GeneralSecurityException
    {
        var store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(file)) {
            store.load(in, password);
        }
        String alias = store.aliases().nextElement();
        var key = (PrivateKey) store.getKey(alias, password);
        var certificate = (X509Certificate) store.getCertificate(alias);
        if (key == null || certificate == null) {
            throw new IOException("No signing key in " + file);
        }
        String name = commonName(certificate);
        if (expectedUserId != null && !expectedUserId.equals(name)) {
            throw new IOException(
                "The key in " +
                    file +
                    " belongs to someone other than the logged-in user"
            );
        }
        return new Signer(key, certificate, name);
    }

    /** The user id this key belongs to: the name in its certificate. */
    String userId() {
        return userId;
    }

    private static String commonName(X509Certificate certificate) {
        for (String part : certificate
            .getSubjectX500Principal()
            .getName()
            .split(",")) {
            if (part.startsWith("CN=")) {
                return part.substring(3);
            }
        }
        return "";
    }

    /**
     * The fields to send with a request: the statement, the signature and the certificate (all base64).
     * {@code middle} holds what is specific to the action, in the order the server expects.
     */
    Map<String, String> sign(
        String action,
        Map<String, String> middle
    ) throws GeneralSecurityException {
        return sign(action, middle, true);
    }

    /** The signed login: the server's name and nonce and the client's own nonce, which the server gave and used up. */
    Map<String, String> signLogin(
        String server,
        String serverNonce,
        String clientNonce
    ) throws GeneralSecurityException {
        var middle = new LinkedHashMap<String, String>();
        middle.put("server", server);
        middle.put("server_nonce", serverNonce);
        middle.put("client_nonce", clientNonce);
        return sign("login", middle, false);
    }

    static String newNonce() {
        return HexFormat.of().formatHex(random(16));
    }

    private Map<String, String> sign(
        String action,
        Map<String, String> middle,
        boolean withNonce
    ) throws GeneralSecurityException {
        var lines = new LinkedHashMap<String, String>();
        lines.put("action", action);
        lines.putAll(middle);
        lines.put("signer", userId);
        lines.put(
            "time",
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
        );
        if (withNonce) {
            lines.put("nonce", newNonce());
        }

        var text = new StringBuilder(HEADER);
        lines.forEach((name, value) ->
            text.append('\n').append(name).append('=').append(value)
        );
        byte[] statement = text.toString().getBytes(StandardCharsets.UTF_8);

        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(statement);

        var encoder = Base64.getEncoder();
        return Map.of(
            "statement",
            encoder.encodeToString(statement),
            "signature",
            encoder.encodeToString(signature.sign()),
            "certificate",
            encoder.encodeToString(certificate.getEncoded())
        );
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
