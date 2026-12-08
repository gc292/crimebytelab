package pt.tecnico.sirs.common;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The statement checks, with a throw-away Employee CA made by keytool (no files from pki/ needed). */
class StatementVerifierTest {

    static Path dir;
    static StatementVerifier verifier;
    static final UUID BOB = UUID.randomUUID(),
        CHARLIE = UUID.randomUUID();
    static Person bob, charlie, outsider; // outsider: self-signed, not from the CA

    record Person(PrivateKey key, String certificate) {}

    @BeforeAll
    static void setUp(@TempDir Path temp) throws Exception {
        dir = temp;
        keytool(
            "-genkeypair",
            "-alias",
            "ca",
            "-keystore",
            "ca.p12",
            "-dname",
            "CN=Employee CA",
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-ext",
            "bc:c",
            "-ext",
            "ku=keyCertSign"
        );
        keytool(
            "-exportcert",
            "-rfc",
            "-alias",
            "ca",
            "-keystore",
            "ca.p12",
            "-file",
            "ca.pem"
        );
        System.setProperty(
            "EMPLOYEE_CA_FILE",
            dir.resolve("ca.pem").toString()
        );
        verifier = fromFile(dir.resolve("ca.pem"));
        bob = issue("bob", BOB, true);
        charlie = issue("charlie", CHARLIE, true);
        outsider = issue("outsider", BOB, false);
    }

    /** fromEnvironment reads a variable, so go through the constructor by reflection. */
    static StatementVerifier fromFile(Path pem) throws Exception {
        X509Certificate ca;
        try (var in = Files.newInputStream(pem)) {
            ca = (X509Certificate) CertificateFactory.getInstance(
                "X.509"
            ).generateCertificate(in);
        }
        var constructor = StatementVerifier.class.getDeclaredConstructor(
            X509Certificate.class
        );
        constructor.setAccessible(true);
        return constructor.newInstance(ca);
    }

    static void keytool(String... args) throws Exception {
        var command = new java.util.ArrayList<>(
            java.util.List.of(
                Path.of(
                    System.getProperty("java.home"),
                    "bin",
                    "keytool"
                ).toString(),
                "-storepass",
                "changeit",
                "-keypass",
                "changeit",
                "-noprompt"
            )
        );
        command.addAll(java.util.List.of(args));
        var process = new ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
    }

    static Person issue(String alias, UUID id, boolean byCa) throws Exception {
        String store = alias + ".p12";
        keytool(
            "-genkeypair",
            "-alias",
            alias,
            "-keystore",
            store,
            "-dname",
            "CN=" + id,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-ext",
            "ku=digitalSignature"
        );
        if (byCa) {
            keytool(
                "-certreq",
                "-alias",
                alias,
                "-keystore",
                store,
                "-file",
                alias + ".csr"
            );
            keytool(
                "-gencert",
                "-alias",
                "ca",
                "-keystore",
                "ca.p12",
                "-infile",
                alias + ".csr",
                "-outfile",
                alias + ".pem",
                "-rfc",
                "-ext",
                "ku=digitalSignature"
            );
            keytool(
                "-importcert",
                "-alias",
                "ca",
                "-keystore",
                store,
                "-file",
                "ca.pem"
            );
            keytool(
                "-importcert",
                "-alias",
                alias,
                "-keystore",
                store,
                "-file",
                alias + ".pem"
            );
        }
        var ks = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(dir.resolve(store))) {
            ks.load(in, "changeit".toCharArray());
        }
        var key = (PrivateKey) ks.getKey(alias, "changeit".toCharArray());
        return new Person(
            key,
            Base64.getEncoder().encodeToString(
                ks.getCertificate(alias).getEncoded()
            )
        );
    }

    static String statement(
        String action,
        UUID signer,
        Instant time,
        String nonce,
        String... middle
    ) {
        var text = new StringBuilder(
            "CBL-SIGNED-ACTION-1\naction=" + action + "\n"
        );
        for (String line : middle) {
            text.append(line).append('\n');
        }
        text.append("signer=")
            .append(signer)
            .append("\ntime=")
            .append(time.truncatedTo(ChronoUnit.SECONDS));
        return text.append("\nnonce=").append(nonce).toString();
    }

    static final String NONCE = "00112233445566778899aabbccddeeff";

    static String download(UUID signer, Instant time, String nonce) {
        return statement(
            "evidence_download",
            signer,
            time,
            nonce,
            "case=C-1",
            "evidence=e1"
        );
    }

    static final Map<String, String> EXPECTED = Map.of(
        "case",
        "C-1",
        "evidence",
        "e1"
    );

    static StatementVerifier.Verified verify(
        String statement,
        Person signedBy,
        Person certificate,
        UUID loggedIn,
        Map<String, String> expected
    ) throws Exception {
        byte[] bytes = statement.getBytes(StandardCharsets.UTF_8);
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(signedBy.key());
        signature.update(bytes);
        var b64 = Base64.getEncoder();
        return verifier.verify(
            b64.encodeToString(bytes),
            b64.encodeToString(signature.sign()),
            certificate.certificate(),
            "evidence_download",
            loggedIn,
            expected,
            Instant.now()
        );
    }

    static void rejected(
        int status,
        String contains,
        org.junit.jupiter.api.function.Executable run
    ) {
        var e = assertThrows(StatementVerifier.Rejected.class, run);
        assertEquals(status, e.status(), e.getMessage());
        assertTrue(e.getMessage().contains(contains), e.getMessage());
    }

    @Test
    void validStatement() throws Exception {
        var ok = verify(
            download(BOB, Instant.now(), NONCE),
            bob,
            bob,
            BOB,
            EXPECTED
        );
        assertEquals(BOB, ok.signer());
        assertEquals("evidence_download", ok.action());
        assertEquals("e1", ok.fields().get("evidence"));
    }

    @Test
    void statementForAnotherRequest() {
        rejected(400, "does not match", () ->
            verify(
                download(BOB, Instant.now(), NONCE),
                bob,
                bob,
                BOB,
                Map.of("case", "C-2", "evidence", "e1")
            )
        );
        rejected(400, "does not match", () ->
            verify(
                download(BOB, Instant.now(), NONCE),
                bob,
                bob,
                BOB,
                Map.of("case", "C-1", "evidence", "e2")
            )
        );
    }

    @Test
    void wrongSigner() {
        rejected(403, "right user", () ->
            verify(
                download(CHARLIE, Instant.now(), NONCE),
                charlie,
                charlie,
                BOB,
                EXPECTED
            )
        );
        // signed by charlie, claiming to be bob
        rejected(403, "someone else", () ->
            verify(
                download(BOB, Instant.now(), NONCE),
                charlie,
                charlie,
                BOB,
                EXPECTED
            )
        );
        rejected(403, "not valid", () ->
            verify(
                download(BOB, Instant.now(), NONCE),
                charlie,
                bob,
                BOB,
                EXPECTED
            )
        );
    }

    @Test
    void staleOrFutureTime() {
        rejected(400, "not recent", () ->
            verify(
                download(BOB, Instant.now().minusSeconds(600), NONCE),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
        rejected(400, "not recent", () ->
            verify(
                download(BOB, Instant.now().plusSeconds(600), NONCE),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
    }

    @Test
    void certificateNotFromTheEmployeeCa() {
        rejected(403, "Employee CA", () ->
            verify(
                download(BOB, Instant.now(), NONCE),
                outsider,
                outsider,
                BOB,
                EXPECTED
            )
        );
    }

    @Test
    void changedAfterSigning() throws Exception {
        byte[] bytes = download(BOB, Instant.now(), NONCE).getBytes(
            StandardCharsets.UTF_8
        );
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(bob.key());
        signature.update(bytes);
        byte[] signed = signature.sign();
        bytes[bytes.length - 1] = '0';
        var b64 = Base64.getEncoder();
        rejected(403, "signature", () ->
            verifier.verify(
                b64.encodeToString(bytes),
                b64.encodeToString(signed),
                bob.certificate(),
                "evidence_download",
                BOB,
                EXPECTED,
                Instant.now()
            )
        );
    }

    @Test
    void malformedStatements() {
        Instant now = Instant.now();
        rejected(400, "does not start", () ->
            verify("nope\naction=evidence_download", bob, bob, BOB, EXPECTED)
        );
        rejected(400, "not a evidence_download", () ->
            verify(
                statement(
                    "case_assignment",
                    BOB,
                    now,
                    NONCE,
                    "case=C-1",
                    "user=" + CHARLIE
                ),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
        rejected(400, "not a evidence_download", () ->
            verify(
                statement(
                    "evidence_download",
                    BOB,
                    now,
                    NONCE,
                    "evidence=e1",
                    "case=C-1"
                ),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        ); // order
        rejected(400, "not a evidence_download", () ->
            verify(
                statement(
                    "evidence_download",
                    BOB,
                    now,
                    NONCE,
                    "case=C-1",
                    "evidence=e1",
                    "extra=1"
                ),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
        rejected(400, "malformed", () ->
            verify(
                statement(
                    "evidence_download",
                    BOB,
                    now,
                    NONCE,
                    "case=C-1",
                    "case=C-2",
                    "evidence=e1"
                ),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
        rejected(400, "nonce", () ->
            verify(download(BOB, now, "XYZ"), bob, bob, BOB, EXPECTED)
        );
        rejected(400, "nonce", () ->
            verify(
                download(BOB, now, NONCE.toUpperCase()),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
        rejected(400, "valid text", () ->
            verify(
                download(BOB, now, NONCE).replace("\n", "\r\n"),
                bob,
                bob,
                BOB,
                EXPECTED
            )
        );
    }

    @Test
    void missingParts() {
        rejected(400, "must be signed", () ->
            verifier.verify(
                null,
                null,
                null,
                "evidence_download",
                BOB,
                EXPECTED,
                Instant.now()
            )
        );
        rejected(400, "base64", () ->
            verifier.verify(
                "!!",
                "!!",
                "!!",
                "evidence_download",
                BOB,
                EXPECTED,
                Instant.now()
            )
        );
    }

    @Test
    void serialIsLowerCaseHexWithoutLeadingZeros() throws Exception {
        var der = Base64.getDecoder().decode(bob.certificate());
        var cert = (X509Certificate) CertificateFactory.getInstance(
            "X.509"
        ).generateCertificate(new ByteArrayInputStream(der));
        assertEquals(
            cert.getSerialNumber().toString(16),
            StatementVerifier.serialOf(cert)
        );
    }
}
