package pt.tecnico.sirs.casemanagerserver;

import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import pt.tecnico.sirs.common.Debug;

import java.io.IOException;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The commands of the employees. Managers can access every case; other users only the cases
 * they are assigned to. Every request with a valid token is written to the audit log,
 * whether it succeeds or is refused.
 */
final class Cases {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> CASE_ROLES = Set.of("lead", "examiner", "reviewer");
    private static final String UI_SERVER = "CN=employee-ui-server,O=CrimeByteLab";
    // the VPN tunnel, then the ui, auth and cases networks
    private static final Set<String> INTERNAL_NETWORKS = Set.of("10.10.90.", "10.10.20.", "10.10.40.", "10.10.50.");

    private final TokenVerifier tokens;
    private final Database db;
    private final EvidenceStore evidence;
    private final KeyVaultClient vault;

    Cases(TokenVerifier tokens, Database db, EvidenceStore evidence, KeyVaultClient vault) {
        this.tokens = tokens;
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
    private static final class Refused extends RuntimeException {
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
        route(config, "/cases", "create_case", managerOnly(this::create));
        route(config, "/cases/assign", "assign_case", managerOnly(this::assign));
        route(config, "/cases/remove", "remove_access", managerOnly(this::remove));
    }

    /** The only way to add a command, so none can skip the check of the token. */
    private void route(JavalinConfig config, String path, String operation, Command command) {
        config.routes.post(path, ctx -> {
            var token = tokens.verify(ctx.header("Authorization"));
            if (token.isEmpty()) {
                ctx.status(401).json(Map.of("error", "invalid token"));
                return;
            }
            var call = new Call(ctx, token.get(), operation);
            try {
                command.run(call);
            } catch (Refused e) {
                Debug.log("case-manager-server", operation + " REFUSED: " + e.getMessage());
                db.transaction(connection -> {
                    audit(connection, call, "refused: " + e.getMessage());
                    return null;
                });
                ctx.status(e.status).json(Map.of("error", e.getMessage()));
            }
        });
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
            var rows = Database.query(connection, """
                    SELECT number FROM cases c
                    WHERE status <> 'closed' AND (? OR EXISTS (
                        SELECT 1 FROM case_assignments a
                        WHERE a.case_id = c.id AND a.user_id = ? AND a.revoked_at IS NULL))
                    ORDER BY number""", call.isManager(), call.userId);
            audit(connection, call, "ok");
            call.ctx.json(Map.of("cases", rows.stream().map(row -> row.get("number")).toList()));
            return null;
        });
    }

    private void read(Call call) throws Exception {
        String number = field(body(call), "caseId", 100);
        call.detail.put("case", number);
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            var answer = new LinkedHashMap<>(Database.query(connection, """
                    SELECT number, title, requester, status, created_by, created_at, closed_at
                    FROM cases WHERE id = ?""", found.id()).get(0));
            answer.put("evidence", Database.query(connection, """
                    SELECT id, name, size_bytes, hash_algo, encode(hash, 'hex') AS hash, acquired_by, acquired_at
                    FROM evidence_items WHERE case_id = ? ORDER BY acquired_at""", found.id()));
            audit(connection, call, "ok");
            call.ctx.json(answer);
            return null;
        });
    }

    private void upload(Call call) throws Exception {
        String number = call.ctx.formParam("caseId");
        String digest = call.ctx.formParam("sha256");
        var file = call.ctx.uploadedFile("file");
        if (number == null || number.isBlank() || number.length() > 100 || file == null
                || digest == null || !digest.matches("[0-9a-fA-F]{64}")) {
            throw new Refused(400, "caseId, sha256 and file are required");
        }
        call.detail.put("case", number);
        var found = db.transaction(connection -> accessibleCase(connection, call, number));

        UUID id = UUID.randomUUID();
        byte[] hash = HexFormat.of().parseHex(digest);
        byte[] key = vault.unwrap(found.wrappedKey());
        long size;
        try (var content = file.content()) {
            var stored = evidence.store(content, key, found.id(), id, hash);
            if (stored.isEmpty()) {
                throw new Refused(400, "sha256 does not match the file received");
            }
            size = stored.getAsLong();
        }

        boolean recorded = false;
        try {
            db.transaction(connection -> {
                Database.update(connection, """
                        INSERT INTO evidence_items (id, case_id, ref, name, size_bytes, hash, acquired_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""",
                        id, found.id(), id.toString(), file.filename(), size, hash, call.userId);
                Database.update(connection, """
                        INSERT INTO integrity_checks (evidence_id, trigger_event, computed_hash, ok, checked_by)
                        VALUES (?, 'ingest', ?, true, ?)""", id, hash, call.userId);
                Database.update(connection,
                        "INSERT INTO custody_events (evidence_id, to_user, reason) VALUES (?, ?, 'acquisition')",
                        id, call.userId);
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
        call.ctx.status(201).json(Map.of("caseId", number, "evidenceId", id, "sizeBytes", size));
    }

    private void create(Call call) throws Exception {
        var body = body(call);
        String number = field(body, "number", 100);
        String title = field(body, "title", 200);
        String requester = field(body, "requester", 200);
        call.detail.put("case", number);

        var key = new byte[32]; // AES-256, only ever stored wrapped by the Key Vault
        new SecureRandom().nextBytes(key);
        byte[] wrapped = vault.wrap(key);

        db.transaction(connection -> {
            var created = Database.query(connection, """
                    INSERT INTO cases (number, title, requester, wrapped_key, created_by)
                    VALUES (?, ?, ?, ?, ?) ON CONFLICT (number) DO NOTHING RETURNING id""",
                    number, title, requester, wrapped, call.userId);
            if (created.isEmpty()) {
                throw new Refused(409, "case number already exists");
            }
            call.caseId = (UUID) created.get(0).get("id");
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.status(201).json(Map.of("caseId", number));
    }

    private void assign(Call call) throws Exception {
        var body = body(call);
        String number = field(body, "caseId", 100);
        call.detail.put("case", number);
        UUID user = userId(body);
        String caseRole = field(body, "caseRole", 20);
        if (!CASE_ROLES.contains(caseRole)) {
            throw new Refused(400, "caseRole must be lead, examiner or reviewer");
        }
        call.detail.put("user", user.toString());
        call.detail.put("caseRole", caseRole);
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            // a removed assignment is reactivated; the history stays in the audit log
            Database.update(connection, """
                    INSERT INTO case_assignments (case_id, user_id, case_role, assigned_by) VALUES (?, ?, ?, ?)
                    ON CONFLICT (case_id, user_id) DO UPDATE SET case_role = EXCLUDED.case_role,
                        assigned_by = EXCLUDED.assigned_by, assigned_at = now(), revoked_at = NULL""",
                    found.id(), user, caseRole, call.userId);
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.json(Map.of("caseId", number, "userId", user, "caseRole", caseRole));
    }

    private void remove(Call call) throws Exception {
        var body = body(call);
        String number = field(body, "caseId", 100);
        call.detail.put("case", number);
        UUID user = userId(body);
        call.detail.put("user", user.toString());
        db.transaction(connection -> {
            var found = accessibleCase(connection, call, number);
            int removed = Database.update(connection, """
                    UPDATE case_assignments SET revoked_at = now()
                    WHERE case_id = ? AND user_id = ? AND revoked_at IS NULL""", found.id(), user);
            if (removed == 0) {
                throw new Refused(404, "that user has no access to the case");
            }
            audit(connection, call, "ok");
            return null;
        });
        call.ctx.json(Map.of("caseId", number, "userId", user, "removed", true));
    }

    private record Case(UUID id, byte[] wrappedKey) { }

    /**
     * The case with that number, if this user may access it. Only managers are told that a
     * case does not exist, so others cannot find out which numbers are in use.
     */
    private Case accessibleCase(Connection connection, Call call, String number) throws SQLException {
        var rows = Database.query(connection, "SELECT id, wrapped_key FROM cases WHERE number = ?", number);
        if (!rows.isEmpty()) {
            call.caseId = (UUID) rows.get(0).get("id");
        }
        boolean allowed = call.isManager() || !rows.isEmpty() && !Database.query(connection, """
                SELECT 1 AS found FROM case_assignments
                WHERE case_id = ? AND user_id = ? AND revoked_at IS NULL""", call.caseId, call.userId).isEmpty();
        if (!allowed) {
            throw new Refused(403, "no access to this case");
        }
        if (rows.isEmpty()) {
            throw new Refused(404, "no such case");
        }
        return new Case(call.caseId, (byte[]) rows.get(0).get("wrapped_key"));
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
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > maxLength) {
            throw new Refused(400, name + " is required, with at most " + maxLength + " characters");
        }
        return value.asText().trim();
    }

    private static UUID userId(JsonNode body) {
        String value = field(body, "userId", 36);
        if (!value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw new Refused(400, "userId must be a user id (UUID)");
        }
        return UUID.fromString(value);
    }

    private void audit(Connection connection, Call call, String outcome) throws SQLException {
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
        Database.update(connection, """
                INSERT INTO audit_log (user_id, case_id, evidence_id, op, source_ip, origin, token_id, detail)
                VALUES (?, ?, ?, ?, ?::inet, ?, ?, ?::jsonb)""",
                call.userId, call.caseId, call.evidenceId, call.operation, address, origin(address),
                String.valueOf(call.token.getId()), json);
    }

    /** X-Client-Origin is only believed when the caller is the Employee UI server. */
    private static String clientAddress(Context ctx) {
        var chain = (X509Certificate[]) ctx.req().getAttribute("jakarta.servlet.request.X509Certificate");
        String forwarded = ctx.header("X-Client-Origin");
        String address = ctx.ip();
        if (forwarded != null && chain != null
                && chain[0].getSubjectX500Principal().getName().equals(UI_SERVER)
                && forwarded.matches("[0-9.]{7,15}|\\[?[0-9a-fA-F:.]*:[0-9a-fA-F:.]*\\]?")) {
            address = forwarded;
        }
        return address.replaceAll("[\\[\\]]", "");
    }

    private static String origin(String address) {
        try {
            if (InetAddress.getByName(address).isLoopbackAddress()
                    || INTERNAL_NETWORKS.stream().anyMatch(address::startsWith)) {
                return "internal";
            }
        } catch (IOException e) {
            Debug.log("case-manager-server", "unreadable client address, recorded as external");
        }
        return "external";
    }
}
