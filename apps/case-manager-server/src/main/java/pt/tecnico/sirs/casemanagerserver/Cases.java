package pt.tecnico.sirs.casemanagerserver;

import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.StatementVerifier;

/**
 * The commands of the employees. Managers can access every case; other users only the cases
 * they are assigned to. Every request with a valid token is written to the audit log,
 * whether it succeeds or is refused.
 */
final class Cases {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String UI_SERVER =
        "CN=employee-ui-server,O=CrimeByteLab";

    private final TokenVerifier tokens;
    private final Database db;
    private final EvidenceStore evidence;
    private final KeyVaultClient vault;
    private final EvidenceMac mac;
    private final SignedActions signedActions;

    Cases(
        TokenVerifier tokens,
        Database db,
        EvidenceStore evidence,
        KeyVaultClient vault,
        EvidenceMac mac,
        SignedActions signedActions
    ) {
        this.tokens = tokens;
        this.mac = mac;
        this.signedActions = signedActions;
        this.db = db;
        this.evidence = evidence;
        this.vault = vault;
    }

    /** One request of an authenticated user. */
    private static final class Call {

        final Context ctx;
        final DecodedJWT token;
        final UUID userId;
        final String operation;
        final Map<String, String> detail = new LinkedHashMap<>();
        UUID caseId;
        UUID evidenceId;

        Call(Context ctx, DecodedJWT token, String operation) {
            this.ctx = ctx;
            this.token = token;
            this.userId = UUID.fromString(token.getSubject());
            this.operation = operation;
        }

        boolean isManager() {
            return "manager".equals(token.getClaim("role").asString());
        }
    }

    /** A request that is answered with an error. */
    static final class Refused extends RuntimeException {

        final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private interface Command {
        void run(Call call) throws Exception;
    }

    void register(JavalinConfig config) {
        route(config, "/cases/list", "list_cases", this::list);
        route(config, "/cases/read", "read_case", this::read);
        route(config, "/cases/evidence", "upload_evidence", this::upload);
        route(config, "/cases/download", "download_evidence", this::download);
        route(config, "/cases/check", "check_evidence", this::check);
        route(config, "/cases", "create_case", managerOnly(this::create));
        route(
            config,
            "/cases/assign",
            "assign_case",
            managerOnly(this::assign)
        );
        route(
            config,
            "/cases/remove-access",
            "remove_access",
            managerOnly(this::remove)
        );
        route(
            config,
            "/cases/audit",
            "read_audit",
            managerOnly(this::readAudit)
        );
        route(
            config,
            "/cases/revoke-certificate",
            "revoke_certificate",
            managerOnly(this::revokeCertificate)
        );
    }

    /** The only way to add a command, so none can skip the checks of the caller and the token. */
    private void route(
        JavalinConfig config,
        String path,
        String operation,
        Command command
    ) {
        config.routes.post(path, ctx -> {
            if (!fromUiServer(ctx)) {
                Debug.log(
                    "case-manager-server",
                    operation + " REFUSED: caller is not the UI server"
                );
                ctx.status(403).json(Map.of("error", "not allowed"));
                return;
            }
            var token = tokens.verify(ctx.header("Authorization"));
            if (token.isEmpty()) {
                ctx.status(401).json(Map.of("error", "invalid token"));
                return;
            }
            var call = new Call(ctx, token.get(), operation);
            try {
                command.run(call);
            } catch (Exception failure) {
                Refused e;
                if (failure instanceof Refused refused) {
                    e = refused;
                } else if (
                    operation.equals("upload_evidence") &&
                    oversizedMultipart(failure)
                ) {
                    e = new Refused(413, "the evidence upload is too large");
                } else {
                    throw failure;
                }
                Debug.log(
                    "case-manager-server",
                    operation + " REFUSED: " + e.getMessage()
                );
                db.transaction(connection -> {
                    audit(connection, call, "refused: " + e.getMessage());
                    return null;
                });
                ctx.status(e.status).json(Map.of("error", e.getMessage()));
            }
        });
    }

    /** Jetty wraps multipart size limits in a ServletException, not an HTTP 413. */
    static boolean oversizedMultipart(Exception failure) {
        if (!(failure instanceof ServletException)) {
            return false;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (
                cause instanceof IllegalStateException &&
                cause.getMessage() != null &&
                (cause.getMessage().startsWith("max file size exceeded:") ||
                    cause.getMessage().startsWith("max length exceeded:"))
            ) {
                return true;
            }
        }
        return false;
    }

    private byte[] wrapKey(byte[] key) {
        try {
            return vault.wrap(key);
        } catch (IOException | InterruptedException e) {
            throw vaultUnavailable(e);
        }
    }

    private byte[] unwrapKey(byte[] wrappedKey) {
        try {
            return vault.unwrap(wrappedKey);
        } catch (IOException | InterruptedException e) {
            throw vaultUnavailable(e);
        }
    }

    /** The cause goes to the log; the caller only learns that the key service is not available. */
    private static Refused vaultUnavailable(Exception e) {
        System.err.println("key vault: " + e);
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        return new Refused(502, "the key service is not available");
    }

    private static Command managerOnly(Command command) {
        return call -> {
            if (!call.isManager()) {
                throw new Refused(403, "managers only");
            }
            command.run(call);
        };
    }

    /** The numbers of the cases not yet closed: all of them for managers, else the assigned ones. */
    private void list(Call call) throws Exception {
        db.transaction(connection -> {
            var rows = Database.query(
                connection,
                """
                SELECT number FROM cases c
                WHERE status <> 'closed' AND (? OR EXISTS (
                    SELECT 1 FROM case_assignments a
                    WHERE a.case_id = c.id AND a.user_id = ? AND a.revoked_at IS NULL))
                ORDER BY number""",
                call.isManager(),
                call.userId
            );
            audit(connection, call, "ok");
            call.ctx.json(
                Map.of(
                    "cases",
                    rows
                        .stream()
                        .map(row -> row.get("number"))
                        .toList()
                )
            );
            return null;
        });
    }

    /**
     * The latest entries of the audit log (newest first), optionally of one case, and whether the hash chain is
     * intact: every row must carry the hash of the row before it. Reading the log is itself recorded in it.
     */
    private void readAudit(Call call) throws Exception {
        var body = body(call);
        int limit = Math.max(1, Math.min(200, body.path("limit").asInt(20)));
        String number = body.path("caseId").asText("");
        call.detail.put("limit", String.valueOf(limit));
        if (!number.isEmpty()) {
            call.detail.put("case", number);
        }
        db.transaction(connection -> {
            var rows = Database.query(
                connection,
                """
                SELECT a.id, a.ts, a.user_id, c.number AS case_number, a.evidence_id, a.op,
                       host(a.source_ip) AS source_ip, a.detail::text AS detail
                FROM audit_log a LEFT JOIN cases c ON c.id = a.case_id
                WHERE (? = '' OR c.number = ?)
                ORDER BY a.id DESC LIMIT ?""",
                number,
                number,
                limit
            );
            var broken = Database.query(
                connection,
                """
                SELECT count(*) AS broken FROM (
                    SELECT prev_hash, lag(row_hash) OVER (ORDER BY id) AS before FROM audit_log) t
                WHERE before IS NOT NULL AND prev_hash <> before"""
            );
            audit(connection, call, "ok");
            var entries = new java.util.ArrayList<Map<String, Object>>();
            for (var row : rows) {
                var entry = new java.util.LinkedHashMap<String, Object>();
                entry.put("id", String.valueOf(row.get("id")));
                entry.put("time", String.valueOf(row.get("ts")));
                entry.put("userId", String.valueOf(row.get("user_id")));
                entry.put("case", row.get("case_number") == null ? "" : row.get("case_number"));
                entry.put("op", row.get("op"));
                entry.put("sourceIp", String.valueOf(row.get("source_ip")));
                entry.put("detail", row.get("detail") == null ? "" : row.get("detail"));
                entries.add(entry);
            }
            call.ctx.json(
                Map.of(
                    "chainIntact",
                    ((Number) broken.get(0).get("broken")).longValue() == 0,
                    "entries",
                    entries
                )
            );
            return null;
        });
    }

    private void read(Call call) throws Exception {
        String number = field(body(call), "caseId", 100);
        call.detail.put("case", number);
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            var answer = new LinkedHashMap<>(
                Database.query(
                    connection,
                    """
                    SELECT number, title, requester, status, created_by, created_at, closed_at
                    FROM cases WHERE id = ?""",
                    found.id()
                ).get(0)
            );
            var items = new java.util.ArrayList<Map<String, Object>>();
            for (var row : Database.query(
                connection,
                """
                SELECT id, name, size_bytes, hash_algo, hash, mac, acquired_by, acquired_at
                FROM evidence_items WHERE case_id = ? ORDER BY acquired_at""",
                found.id()
            )) {
                var item = new LinkedHashMap<String, Object>(row);
                byte[] sha = (byte[]) item.remove("hash");
                boolean valid = mac.matches(
                    (byte[]) item.remove("mac"),
                    found.id(),
                    (UUID) row.get("id"),
                    (String) row.get("name"),
                    ((Number) row.get("size_bytes")).longValue(),
                    sha,
                    (UUID) row.get("acquired_by")
                );
                item.put("hash", HexFormat.of().formatHex(sha));
                item.put("macValid", valid);
                if (!valid) {
                    call.detail.put(
                        "integrity",
                        "HMAC mismatch on item " + row.get("id")
                    );
                }
                items.add(item);
            }
            answer.put("evidence", items);
            if (call.isManager()) {
                // who has, or had, access: only for managers, since an examiner has no need to know their colleagues
                var people = new java.util.ArrayList<Map<String, Object>>();
                for (var row : Database.query(
                    connection,
                    """
                    SELECT user_id, assigned_by, assigned_at, revoked_at
                    FROM case_assignments WHERE case_id = ? ORDER BY assigned_at""",
                    found.id()
                )) {
                    var person = new LinkedHashMap<String, Object>();
                    person.put("userId", String.valueOf(row.get("user_id")));
                    person.put("active", row.get("revoked_at") == null);
                    person.put("assignedBy", String.valueOf(row.get("assigned_by")));
                    person.put("assignedAt", String.valueOf(row.get("assigned_at")));
                    person.put("revokedAt", row.get("revoked_at") == null ? "" : String.valueOf(row.get("revoked_at")));
                    people.add(person);
                }
                answer.put("assignments", people);
            }
            audit(connection, call, "ok");
            call.ctx.json(answer);
            return null;
        });
    }

    private void upload(Call call) throws Exception {
        String number = call.ctx.formParam("caseId");
        String digest = call.ctx.formParam("sha256");
        var file = call.ctx.uploadedFile("file");
        if (
            number == null ||
            number.isBlank() ||
            number.length() > 100 ||
            file == null ||
            digest == null ||
            !digest.matches("[0-9a-fA-F]{64}")
        ) {
            throw new Refused(400, "caseId, sha256 and file are required");
        }
        call.detail.put("case", number);
        // the signer vouches for the file: its name and hash now, its size once it has been received
        var signed = signedActions.verify(
            call.ctx.formParam("statement"),
            call.ctx.formParam("signature"),
            call.ctx.formParam("certificate"),
            "evidence_transfer",
            call.userId,
            Map.of(
                "case",
                number,
                "name",
                file.filename(),
                "sha256",
                digest.toLowerCase()
            ),
            Instant.now()
        );
        var found = db.transaction(connection ->
            accessibleCase(connection, call, number)
        );
        if ("closed".equals(found.status())) {
            throw new Refused(409, "the case is closed");
        }

        UUID id = UUID.randomUUID();
        byte[] hash = HexFormat.of().parseHex(digest);
        byte[] key = unwrapKey(found.wrappedKey());
        long size;
        try (var content = file.content()) {
            var stored = evidence.store(content, key, found.id(), id, hash);
            if (stored.isEmpty()) {
                throw new Refused(
                    400,
                    "sha256 does not match the file received"
                );
            }
            size = stored.getAsLong();
        }
        if (!String.valueOf(size).equals(signed.fields().get("size"))) {
            evidence.delete(id);
            throw new Refused(
                400,
                "the size in the signed statement is not the size received"
            );
        }

        boolean recorded = false;
        try {
            db.transaction(connection -> {
                Database.update(
                    connection,
                    """
                    INSERT INTO evidence_items (id, case_id, ref, name, size_bytes, hash, mac, acquired_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                    id,
                    found.id(),
                    id.toString(),
                    file.filename(),
                    size,
                    hash,
                    mac.compute(
                        found.id(),
                        id,
                        file.filename(),
                        size,
                        hash,
                        call.userId
                    ),
                    call.userId
                );
                Database.update(
                    connection,
                    """
                    INSERT INTO integrity_checks (evidence_id, trigger_event, computed_hash, ok, checked_by)
                    VALUES (?, 'ingest', ?, true, ?)""",
                    id,
                    hash,
                    call.userId
                );
                // the signed statement is the proof of the handover, and is linked to it
                UUID signedAction = signedActions.record(
                    connection,
                    signed,
                    found.id(),
                    id
                );
                Database.update(
                    connection,
                    """
                    INSERT INTO custody_events (evidence_id, to_user, reason, signed_action_id)
                    VALUES (?, ?, 'acquisition', ?)""",
                    id,
                    call.userId,
                    signedAction
                );
                call.detail.put("signedAction", signedAction.toString());
                call.evidenceId = id;
                audit(connection, call, "ok");
                return null;
            });
            recorded = true;
        } finally {
            if (!recorded) {
                call.evidenceId = null;
                evidence.delete(id);
            }
        }
        call.ctx
            .status(201)
            .json(
                Map.of("caseId", number, "evidenceId", id, "sizeBytes", size)
            );
    }

    /**
     * Hands out an item, after checking it. The check is the same each time (see {@link #verifyItem}); it is
     * recorded in integrity_checks whatever its outcome, and nothing is released if it fails.
     */
    private void download(Call call) throws Exception {
        var checked = verifyAccessibleItem(call, true);
        if (!checked.ok()) {
            throw new Refused(
                409,
                "integrity check failed: " + checked.problem()
            );
        }
        db.transaction(connection -> {
            audit(connection, call, "ok");
            return null;
        });
        call.ctx
            .status(200)
            .contentType("application/octet-stream")
            .result(checked.content());
    }

    /** Runs the integrity check of an item and reports it, without handing the item out. */
    private void check(Call call) throws Exception {
        var checked = verifyAccessibleItem(call, false);
        call.detail.put(
            "integrity",
            checked.ok() ? "ok" : "FAILED: " + checked.problem()
        );
        db.transaction(connection -> {
            audit(connection, call, "ok");
            return null;
        });
        var answer = new LinkedHashMap<String, Object>();
        answer.put("evidenceId", call.evidenceId);
        answer.put("ok", checked.ok());
        answer.put("sha256", HexFormat.of().formatHex(checked.computedHash()));
        if (!checked.ok()) {
            answer.put("problem", checked.problem());
        }
        call.ctx.json(answer);
    }

    private record Checked(
        byte[] content,
        byte[] computedHash,
        boolean ok,
        String problem
    ) {}

    private Checked verifyAccessibleItem(
        Call call,
        boolean signedDownload
    ) throws Exception {
        var body = body(call);
        String number = field(body, "caseId", 100);
        String id = field(body, "evidenceId", 36);
        if (!id.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw new Refused(400, "evidenceId must be an evidence id (UUID)");
        }
        call.detail.put("case", number);
        call.detail.put("evidence", id);
        UUID evidenceId = UUID.fromString(id);
        // a download is signed by whoever takes the file; the statement is stored, and its nonce used up,
        // before anything is read, so a captured request cannot be sent again whatever the check says
        var signed = signedDownload
            ? signedActions.verify(
                  text(body, "statement"),
                  text(body, "signature"),
                  text(body, "certificate"),
                  "evidence_download",
                  call.userId,
                  Map.of("case", number, "evidence", id.toLowerCase()),
                  Instant.now()
              )
            : null;
        var found = db.transaction(connection -> {
            var accessible = accessibleCase(connection, call, number);
            if (signed != null) {
                call.detail.put(
                    "signedAction",
                    signedActions
                        .record(connection, signed, accessible.id(), evidenceId)
                        .toString()
                );
            }
            return accessible;
        });
        return verifyItem(call, found, evidenceId);
    }

    /**
     * The integrity check: the stored file must decrypt (AES-GCM, tied to its case, item and hash), its
     * SHA-256 and size must be the recorded ones, and the HMAC of the record must match, so that a changed
     * file, a changed record or a file moved to another item are each noticed. The check is written to
     * integrity_checks with the hash that was computed (zeros if the file could not be read at all).
     */
    private Checked verifyItem(
        Call call,
        Case found,
        UUID evidenceId
    ) throws Exception {
        var rows = db.transaction(connection ->
            Database.query(
                connection,
                """
                SELECT name, size_bytes, hash, mac, acquired_by FROM evidence_items WHERE id = ? AND case_id = ?""",
                evidenceId,
                found.id()
            )
        );
        if (rows.isEmpty()) {
            throw new Refused(404, "no such evidence in this case");
        }
        call.evidenceId = evidenceId;
        var row = rows.get(0);
        byte[] recorded = (byte[]) row.get("hash");
        String name = (String) row.get("name");
        long size = ((Number) row.get("size_bytes")).longValue();

        byte[] key = unwrapKey(found.wrappedKey());
        byte[] content = null;
        String problem = null;
        try {
            content = evidence.read(evidenceId, key, found.id(), recorded);
        } catch (IOException | GeneralSecurityException e) {
            problem =
                "the stored file is missing, was changed, or does not belong to this item";
        }
        byte[] computed =
            content == null
                ? new byte[32]
                : MessageDigest.getInstance("SHA-256").digest(content);
        if (problem == null && !MessageDigest.isEqual(computed, recorded)) {
            problem = "the content does not have the recorded SHA-256";
        }
        if (problem == null && content.length != size) {
            problem = "the size is not the recorded size";
        }
        if (
            problem == null &&
            !mac.matches(
                (byte[]) row.get("mac"),
                found.id(),
                evidenceId,
                name,
                size,
                recorded,
                (UUID) row.get("acquired_by")
            )
        ) {
            problem = "the record was changed (its HMAC does not match)";
        }
        boolean ok = problem == null;
        db.transaction(connection -> {
            Database.update(
                connection,
                """
                INSERT INTO integrity_checks (evidence_id, trigger_event, computed_hash, ok, checked_by)
                VALUES (?, 'access', ?, ?, ?)""",
                evidenceId,
                computed,
                ok,
                call.userId
            );
            return null;
        });
        if (!ok) {
            System.err.println(
                "WARNING: integrity check FAILED for evidence " +
                    evidenceId +
                    ": " +
                    problem
            );
        }
        return new Checked(ok ? content : null, computed, ok, problem);
    }

    private void create(Call call) throws Exception {
        var body = body(call);
        String title = field(body, "title", 200);
        String requester = field(body, "requester", 200);

        var key = new byte[32]; // AES-256, only ever stored wrapped by the Key Vault
        new SecureRandom().nextBytes(key);
        byte[] wrapped = wrapKey(key);

        // The number is never chosen by the client: the database issues it from a sequence (CBL-<year>-<counter>),
        // so two managers creating a case at the same moment cannot get the same one.
        String number = db.transaction(connection -> {
            var created = Database.query(
                connection,
                """
                INSERT INTO cases (number, title, requester, wrapped_key, created_by)
                VALUES ('CBL-' || to_char(now(), 'YYYY') || '-' || lpad(nextval('case_number_seq')::text, 4, '0'),
                        ?, ?, ?, ?) RETURNING id, number""",
                title,
                requester,
                wrapped,
                call.userId
            );
            call.caseId = (UUID) created.get(0).get("id");
            String issued = (String) created.get(0).get("number");
            call.detail.put("case", issued);
            audit(connection, call, "ok");
            return issued;
        });
        call.ctx.status(201).json(Map.of("caseId", number));
    }

    private void assign(Call call) throws Exception {
        var body = body(call);
        String number = field(body, "caseId", 100);
        call.detail.put("case", number);
        UUID user = userId(body);
        call.detail.put("user", user.toString());
        // the manager signs the assignment: who gives whom access to which case
        var signed = signedActions.verify(
            text(body, "statement"),
            text(body, "signature"),
            text(body, "certificate"),
            "case_assignment",
            call.userId,
            Map.of("case", number, "user", user.toString()),
            Instant.now()
        );
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            // a removed assignment is reactivated; the history stays in the audit log
            Database.update(
                connection,
                """
                INSERT INTO case_assignments (case_id, user_id, assigned_by) VALUES (?, ?, ?)
                ON CONFLICT (case_id, user_id) DO UPDATE SET
                    assigned_by = EXCLUDED.assigned_by, assigned_at = now(), revoked_at = NULL""",
                found.id(),
                user,
                call.userId
            );
            call.detail.put(
                "signedAction",
                signedActions
                    .record(connection, signed, found.id(), null)
                    .toString()
            );
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.json(Map.of("caseId", number, "userId", user));
    }

    /**
     * Puts a certificate on the revocation list: from now on it cannot sign. Earlier signatures stay valid. The
     * manager signs the revocation. Revoking a certificate twice is not an error.
     */
    private void revokeCertificate(Call call) throws Exception {
        var body = body(call);
        String serial = field(body, "serial", 64);
        if (!serial.matches("[0-9a-f]{1,64}")) {
            throw new Refused(
                400,
                "serial must be lower-case hexadecimal, without leading zeros"
            );
        }
        String reason = body.path("reason").asText("");
        if (
            reason.length() > 200 ||
            reason.chars().anyMatch(Character::isISOControl)
        ) {
            throw new Refused(400, "reason is not valid");
        }
        call.detail.put("serial", serial);
        var signed = signedActions.verify(
            text(body, "statement"),
            text(body, "signature"),
            text(body, "certificate"),
            "certificate_revocation",
            call.userId,
            Map.of("serial", serial),
            Instant.now()
        );
        db.transaction(connection -> {
            call.detail.put(
                "signedAction",
                signedActions.record(connection, signed, null, null).toString()
            );
            int added = Database.update(
                connection,
                """
                INSERT INTO revoked_certs (serial, revoked_by, reason) VALUES (?, ?, ?)
                ON CONFLICT (serial) DO NOTHING""",
                serial,
                call.userId,
                reason.isEmpty() ? null : reason
            );
            call.detail.put("alreadyRevoked", String.valueOf(added == 0));
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.json(Map.of("serial", serial, "revoked", true));
    }

    private void remove(Call call) throws Exception {
        var body = body(call);
        String number = field(body, "caseId", 100);
        call.detail.put("case", number);
        UUID user = userId(body);
        call.detail.put("user", user.toString());
        var signed = signedActions.verify(
            text(body, "statement"),
            text(body, "signature"),
            text(body, "certificate"),
            "assignment_revocation",
            call.userId,
            Map.of("case", number, "user", user.toString()),
            Instant.now()
        );
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            int removed = Database.update(
                connection,
                """
                UPDATE case_assignments SET revoked_at = now()
                WHERE case_id = ? AND user_id = ? AND revoked_at IS NULL""",
                found.id(),
                user
            );
            if (removed == 0) {
                throw new Refused(404, "that user has no access to the case");
            }
            call.detail.put(
                "signedAction",
                signedActions
                    .record(connection, signed, found.id(), null)
                    .toString()
            );
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.json(
            Map.of("caseId", number, "userId", user, "removed", true)
        );
    }

    private record Case(UUID id, byte[] wrappedKey, String status) {}

    /**
     * The case with that number, if this user may access it. Only managers are told that a
     * case does not exist, so others cannot find out which numbers are in use.
     */
    private Case accessibleCase(
        Connection connection,
        Call call,
        String number
    ) throws SQLException {
        var rows = Database.query(
            connection,
            "SELECT id, wrapped_key, status FROM cases WHERE number = ?",
            number
        );
        if (!rows.isEmpty()) {
            call.caseId = (UUID) rows.get(0).get("id");
        }
        boolean allowed =
            call.isManager() ||
            (!rows.isEmpty() &&
                !Database.query(
                    connection,
                    """
                    SELECT 1 AS found FROM case_assignments
                    WHERE case_id = ? AND user_id = ? AND revoked_at IS NULL""",
                    call.caseId,
                    call.userId
                ).isEmpty());
        if (!allowed) {
            throw new Refused(403, "no access to this case");
        }
        if (rows.isEmpty()) {
            throw new Refused(404, "no such case");
        }
        return new Case(
            call.caseId,
            (byte[]) rows.get(0).get("wrapped_key"),
            (String) rows.get(0).get("status")
        );
    }

    private static JsonNode body(Call call) {
        try {
            return JSON.readTree(call.ctx.bodyAsBytes());
        } catch (IOException e) {
            throw new Refused(400, "the body must be JSON");
        }
    }

    private static String field(JsonNode body, String name, int maxLength) {
        var value = body.path(name);
        if (
            !value.isTextual() ||
            value.asText().isBlank() ||
            value.asText().length() > maxLength
        ) {
            throw new Refused(
                400,
                name + " is required, with at most " + maxLength + " characters"
            );
        }
        return value.asText().trim();
    }

    /** A text field that may be missing: the signature fields of an action that must be signed. */
    private static String text(JsonNode body, String name) {
        var value = body.path(name);
        return value.isTextual() ? value.asText() : null;
    }

    private static UUID userId(JsonNode body) {
        String value = field(body, "userId", 36);
        if (
            !value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
        ) {
            throw new Refused(400, "userId must be a user id (UUID)");
        }
        return UUID.fromString(value);
    }

    private void audit(
        Connection connection,
        Call call,
        String outcome
    ) throws SQLException {
        var detail = new LinkedHashMap<>(call.detail);
        detail.put("outcome", outcome);
        String address = clientAddress(call.ctx);
        String json;
        try {
            json = JSON.writeValueAsString(detail);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        // the trigger takes this lock too, but only after the row has its id: taking it first
        // keeps the order of the ids equal to the order of the hash chain
        Database.query(connection, "SELECT pg_advisory_xact_lock(42)");
        Database.update(
            connection,
            """
            INSERT INTO audit_log (user_id, case_id, evidence_id, op, source_ip, token_id, detail)
            VALUES (?, ?, ?, ?, ?::inet, ?, ?::jsonb)""",
            call.userId,
            call.caseId,
            call.evidenceId,
            call.operation,
            address,
            String.valueOf(call.token.getId()),
            json
        );
    }

    /** mTLS accepts every certificate of the Infra CA, so the caller is checked here too. */
    private static boolean fromUiServer(Context ctx) {
        var chain = (X509Certificate[]) ctx
            .req()
            .getAttribute("jakarta.servlet.request.X509Certificate");
        return (
            chain != null &&
            chain[0].getSubjectX500Principal().getName().equals(UI_SERVER)
        );
    }

    /** X-Client-Origin is only believed when the caller is the Employee UI server. */
    private static String clientAddress(Context ctx) {
        String forwarded = ctx.header("X-Client-Origin");
        String address = ctx.ip();
        if (
            forwarded != null &&
            fromUiServer(ctx) &&
            forwarded.matches(
                "[0-9.]{7,15}|\\[?[0-9a-fA-F:.]*:[0-9a-fA-F:.]*\\]?"
            )
        ) {
            address = forwarded;
        }
        return address.replaceAll("[\\[\\]]", "");
    }
}
