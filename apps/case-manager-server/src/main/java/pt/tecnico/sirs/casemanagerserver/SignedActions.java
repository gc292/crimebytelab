package pt.tecnico.sirs.casemanagerserver;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import pt.tecnico.sirs.common.StatementVerifier;
import pt.tecnico.sirs.common.StatementVerifier.Verified;

/**
 * Actions that an employee signs with their own key: assigning a user to a case, ending that access, handing
 * in evidence, and revoking a certificate. The Case Manager acts only on a statement it has verified, and
 * keeps the statement, the signature and the certificate as proof (table signed_actions).
 *
 * The checks of the statement itself (format, signer, freshness, certificate, signature) are
 * {@link StatementVerifier}'s, shared with the Auth server. Here: a certificate on the revocation list
 * (revoked_certs) is refused, and a nonce that was used before is refused, so a captured request cannot be
 * sent again.
 */
final class SignedActions {

    private final StatementVerifier verifier;

    private SignedActions(StatementVerifier verifier) {
        this.verifier = verifier;
    }

    static SignedActions fromEnvironment() {
        return new SignedActions(StatementVerifier.fromEnvironment());
    }

    /** See {@link StatementVerifier#verify}; a refusal becomes the Case Manager's own. */
    Verified verify(
        String statementBase64,
        String signatureBase64,
        String certificateBase64,
        String action,
        UUID loggedIn,
        Map<String, String> expected,
        Instant now
    ) {
        try {
            return verifier.verify(
                statementBase64,
                signatureBase64,
                certificateBase64,
                action,
                loggedIn,
                expected,
                now
            );
        } catch (StatementVerifier.Rejected e) {
            throw new Cases.Refused(e.status(), e.getMessage());
        }
    }

    /**
     * Stores the proof, in the transaction of the action it authorises. Refuses a revoked certificate and a
     * nonce that was used before. Returns the id of the stored statement. {@code caseId} is null for an action
     * that is not about a case.
     */
    UUID record(
        Connection connection,
        Verified signed,
        UUID caseId,
        UUID evidenceId
    ) throws SQLException {
        String serial = StatementVerifier.serialOf(signed.certificate());
        if (
            !Database.query(
                connection,
                "SELECT 1 AS found FROM revoked_certs WHERE serial = ?",
                serial
            ).isEmpty()
        ) {
            throw new Cases.Refused(403, "this certificate has been revoked");
        }
        byte[] der;
        try {
            der = signed.certificate().getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        try {
            var rows = Database.query(
                connection,
                """
                INSERT INTO signed_actions (case_id, evidence_id, action, statement, nonce, signature,
                                            signer_user_id, signer_cert_pem, signer_cert_fp, signed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""",
                caseId,
                evidenceId,
                signed.action(),
                signed.statement(),
                signed.nonce(),
                signed.signature(),
                signed.signer(),
                pem(der),
                sha256(der),
                Timestamp.from(signed.signedAt())
            );
            return (UUID) rows.get(0).get("id");
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new Cases.Refused(
                    409,
                    "this signed statement has already been used"
                );
            }
            throw e;
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(byte[] der) {
        return (
            "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(
                64,
                "\n".getBytes(StandardCharsets.US_ASCII)
            ).encodeToString(der) +
            "\n-----END CERTIFICATE-----\n"
        );
    }
}
