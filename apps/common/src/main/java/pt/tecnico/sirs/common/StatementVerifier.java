package pt.tecnico.sirs.common;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;

/**
 * Checks a statement that an employee signed with their own key. Used by the Auth server (the signed login
 * and the manager's commands on accounts and certificates) and by the Case Manager (assignments, revocations
 * of access, evidence, and the revocation of certificates).
 *
 * The statement is text: the header line, then one "name=value" per line in a fixed order for each action.
 * The signer signs exactly its bytes (SHA256withRSA), so nothing is ever rebuilt on the server. What is
 * checked: the statement is well formed and says what the request does; the signer is who the caller says
 * they are; it is recent; and the certificate was issued by the Employee CA, is valid now, is for signing, is
 * not a CA, has a strong key and names the signer. What it does not check, because it needs state that only
 * the caller has: that the certificate is not revoked, and that the nonce was not used before.
 */
public final class StatementVerifier {

    public static final String HEADER = "CBL-SIGNED-ACTION-1";
    /** How far the signer's clock may differ from this server's. */
    public static final Duration FRESHNESS = Duration.ofMinutes(5);
    private static final int MIN_RSA_BITS = 2048;

    private static final List<String> ON_A_USER = List.of(
        "action",
        "user",
        "signer",
        "time",
        "nonce"
    );
    /** The fields of each action, in the order they are written. A login has no nonce of its own: the server's is the nonce. */
    private static final Map<String, List<String>> FIELDS = Map.of(
        "case_assignment",
        List.of("action", "case", "user", "signer", "time", "nonce"),
        "assignment_revocation",
        List.of("action", "case", "user", "signer", "time", "nonce"),
        "evidence_transfer",
        List.of(
            "action",
            "case",
            "name",
            "size",
            "sha256",
            "signer",
            "time",
            "nonce"
        ),
        "evidence_download",
        List.of("action", "case", "evidence", "signer", "time", "nonce"),
        "certificate_revocation",
        List.of("action", "serial", "signer", "time", "nonce"),
        "account_disable",
        ON_A_USER,
        "account_enable",
        ON_A_USER,
        "login",
        List.of(
            "action",
            "server",
            "server_nonce",
            "client_nonce",
            "signer",
            "time"
        )
    );

    /** A statement that passed every check that needs no stored state. */
    public record Verified(
        String action,
        Map<String, String> fields,
        byte[] statement,
        byte[] signature,
        X509Certificate certificate,
        byte[] nonce,
        UUID signer,
        Instant signedAt
    ) {}

    /** A refusal, with the status and the short message the caller may see. */
    public static final class Rejected extends RuntimeException {

        private final int status;

        public Rejected(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final X509Certificate employeeCa;

    private StatementVerifier(X509Certificate employeeCa) {
        this.employeeCa = employeeCa;
    }

    /** EMPLOYEE_CA_FILE, or employee-ca.pem in TLS_DIR: the certificate of the CA that issues employees' keys. */
    public static StatementVerifier fromEnvironment() {
        var env = System.getenv();
        Path file = env.containsKey("EMPLOYEE_CA_FILE")
            ? Path.of(env.get("EMPLOYEE_CA_FILE"))
            : Path.of(
                  env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls"),
                  "employee-ca.pem"
              );
        try (var in = Files.newInputStream(file)) {
            return new StatementVerifier(
                (X509Certificate) CertificateFactory.getInstance(
                    "X.509"
                ).generateCertificate(in)
            );
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(
                "Cannot read the Employee CA certificate " + file,
                e
            );
        }
    }

    /**
     * @param signerMustBe who the statement must be signed by (the logged-in user, or the account being logged into)
     * @param expected     the fields that the request itself implies, which the statement must repeat exactly,
     *                     so that a signature cannot be reused for another request
     */
    public Verified verify(
        String statementBase64,
        String signatureBase64,
        String certificateBase64,
        String action,
        UUID signerMustBe,
        Map<String, String> expected,
        Instant now
    ) {
        byte[] statement = decode(statementBase64, "statement");
        byte[] signature = decode(signatureBase64, "signature");
        byte[] der = decode(certificateBase64, "certificate");

        var fields = parse(statement, action);
        for (var entry : expected.entrySet()) {
            if (!entry.getValue().equals(fields.get(entry.getKey()))) {
                throw new Rejected(
                    400,
                    "the signed statement does not match the request (" +
                        entry.getKey() +
                        ")"
                );
            }
        }
        UUID signer = uuid(fields.get("signer"), "signer");
        if (!signer.equals(signerMustBe)) {
            throw new Rejected(
                403,
                "the statement is not signed by the right user"
            );
        }
        Instant signedAt = instant(fields.get("time"));
        if (Duration.between(signedAt, now).abs().compareTo(FRESHNESS) > 0) {
            throw new Rejected(400, "the signed statement is not recent");
        }
        byte[] nonce = null;
        if (fields.containsKey("nonce")) {
            String nonceHex = fields.get("nonce");
            if (!nonceHex.matches("[0-9a-f]{32}")) {
                throw new Rejected(
                    400,
                    "the nonce must be 32 lower-case hex digits"
                );
            }
            nonce = HexFormat.of().parseHex(nonceHex);
        }

        X509Certificate certificate = certificate(der, signer, now);
        try {
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(certificate);
            verifier.update(statement);
            if (!verifier.verify(signature)) {
                throw new Rejected(403, "the signature is not valid");
            }
        } catch (GeneralSecurityException e) {
            throw new Rejected(403, "the signature is not valid");
        }
        return new Verified(
            action,
            fields,
            statement,
            signature,
            certificate,
            nonce,
            signer,
            signedAt
        );
    }

    /** The serial of a certificate as the revocation lists write it: lower-case hex, no leading zeros. */
    public static String serialOf(X509Certificate certificate) {
        return certificate.getSerialNumber().toString(16);
    }

    // ------------------------------------------------------------------ checks

    private static Map<String, String> parse(byte[] statement, String action) {
        String text = new String(statement, StandardCharsets.UTF_8);
        if (
            !Arrays.equals(text.getBytes(StandardCharsets.UTF_8), statement) ||
            text.indexOf('\r') >= 0
        ) {
            throw new Rejected(400, "the signed statement is not valid text");
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 2 || !HEADER.equals(lines[0])) {
            throw new Rejected(
                400,
                "the signed statement does not start with " + HEADER
            );
        }
        var fields = new LinkedHashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            int equals = lines[i].indexOf('=');
            if (
                equals < 1 ||
                fields.put(
                    lines[i].substring(0, equals),
                    lines[i].substring(equals + 1)
                ) != null
            ) {
                throw new Rejected(
                    400,
                    "the signed statement has a malformed or repeated line"
                );
            }
        }
        if (
            !FIELDS.containsKey(action) ||
            !action.equals(fields.get("action")) ||
            !List.copyOf(fields.keySet()).equals(FIELDS.get(action))
        ) {
            throw new Rejected(
                400,
                "the signed statement is not a " + action + " statement"
            );
        }
        return fields;
    }

    private X509Certificate certificate(byte[] der, UUID signer, Instant now) {
        X509Certificate certificate;
        try {
            certificate = (X509Certificate) CertificateFactory.getInstance(
                "X.509"
            ).generateCertificate(new ByteArrayInputStream(der));
        } catch (GeneralSecurityException e) {
            throw new Rejected(400, "the certificate cannot be read");
        }
        try {
            certificate.checkValidity(Date.from(now));
            certificate.verify(employeeCa.getPublicKey());
        } catch (GeneralSecurityException e) {
            throw new Rejected(
                403,
                "the certificate is not valid or was not issued by the Employee CA"
            );
        }
        boolean forSigning =
            certificate.getKeyUsage() != null && certificate.getKeyUsage()[0];
        if (
            !certificate
                .getIssuerX500Principal()
                .equals(employeeCa.getSubjectX500Principal()) ||
            certificate.getBasicConstraints() != -1 ||
            !forSigning
        ) {
            throw new Rejected(
                403,
                "the certificate is not an employee's signing certificate"
            );
        }
        if (
            !(certificate.getPublicKey() instanceof RSAPublicKey key) ||
            key.getModulus().bitLength() < MIN_RSA_BITS
        ) {
            throw new Rejected(403, "the certificate's key is too weak");
        }
        if (!signer.toString().equals(commonName(certificate))) {
            throw new Rejected(403, "the certificate belongs to someone else");
        }
        return certificate;
    }

    private static String commonName(X509Certificate certificate) {
        try {
            for (Rdn rdn : new LdapName(
                certificate.getSubjectX500Principal().getName()
            ).getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType())) {
                    return String.valueOf(rdn.getValue());
                }
            }
        } catch (InvalidNameException e) {
            // no name, so no match
        }
        return "";
    }

    private static byte[] decode(String base64, String what) {
        if (base64 == null || base64.isBlank()) {
            throw new Rejected(
                400,
                "this action must be signed: statement, signature and certificate are required"
            );
        }
        try {
            return Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new Rejected(400, "the " + what + " is not valid base64");
        }
    }

    private static UUID uuid(String value, String what) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new Rejected(
                400,
                "the " + what + " in the statement is not a user id"
            );
        }
    }

    private static Instant instant(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new Rejected(400, "the time in the statement is not valid");
        }
    }
}
