package pt.tecnico.sirs.employeecli;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/**
 * Interactive command line of the employee.
 * Manager commands are refused early for other roles. This is only a convenience: the servers
 * check the role too, since a client can be changed or bypassed.
 */
public class EmployeeCliApp {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final BufferedReader in = new BufferedReader(
        new InputStreamReader(System.in)
    );
    private static final Set<String> MANAGER_ONLY = Set.of(
        "create-case",
        "assign-case",
        "remove-case-access",
        "list-accounts",
        "audit-log",
        "disable-account",
        "enable-account",
        "revoke-certificate"
    );

    private ServerClient client;
    private String role; // as told at login; null when not logged in
    private String userId; // likewise
    private Signer signer; // the user's signing key, opened at login

    public static void main(String[] args) throws IOException {
        new EmployeeCliApp().run();
    }

    private void run() throws IOException {
        System.out.println(
            "CrimeByteLab employee CLI. Type 'help' for the commands."
        );
        while (true) {
            System.out.print("> ");
            String line = in.readLine();
            if (line == null) {
                return;
            }
            String command = line.trim();
            if (command.equals("exit")) {
                return;
            }
            try {
                execute(command);
            } catch (
                IOException
                | GeneralSecurityException
                | IllegalArgumentException e
            ) {
                System.out.println("Command failed: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void execute(String command)
        throws IOException, GeneralSecurityException, InterruptedException
    {
        if (
            MANAGER_ONLY.contains(command) &&
            role != null &&
            !role.equals("manager")
        ) {
            System.out.println(
                "Not allowed: only a manager can use " + command
            );
            return;
        }
        switch (command) {
            case "" -> {
            }
            case "help" -> help();
            case "health" -> print(client().get("/health"));
            case "no-cert-test" -> client().tryWithoutCertificate();
            case "login" -> login();
            case "logout" -> {
                print(client().postJson("/auth/logout", ""));
                role = null;
            }
            case "list-cases" -> print(client().postJson("/cases/list", ""));
            case "read-case" -> readCase();
            case "upload-evidence" -> uploadEvidence();
            case "download-evidence" -> downloadEvidence();
            case "check-evidence" -> checkEvidence();
            case "create-case" -> createCase();
            case "assign-case" -> assignCase();
            case "remove-case-access" -> removeCaseAccess();
            case "list-accounts" -> listAccounts();
            case "audit-log" -> auditLog();
            case "disable-account" -> changeAccount(
                "account_disable",
                "/auth/disable-account"
            );
            case "enable-account" -> changeAccount(
                "account_enable",
                "/auth/enable-account"
            );
            case "revoke-certificate" -> revokeCertificate();
            default -> System.out.println("Unknown command. Type 'help'.");
        }
    }

    /** The commands this user can perform: the manager ones are listed only to a logged-in manager. */
    private void help() {
        System.out.println(
            """
            Session
              login                start a session
              logout               end the session
              exit                 leave the program

            Cases
              list-cases           list your active cases (managers: all of them)
              read-case            show a case

            Evidence
              upload-evidence      add a file to a case
              download-evidence    get a file of a case, after an integrity check
              check-evidence       run the integrity check of a file of a case
            """
        );
        if ("manager".equals(role)) {
            System.out.println(
                """
                Managers only
                  create-case          open a new case
                  assign-case          give a user access to a case
                  remove-case-access   remove a user's access to a case
                  list-accounts        show every account, whether it is disabled, and its certificate serials
                  audit-log            show the latest entries of the audit log, and whether its chain is intact
                  disable-account      stop a user from logging in, and end their sessions
                  enable-account       let a disabled user log in again
                  revoke-certificate   stop a signing certificate from being accepted
                """
            );
        }
        System.out.println(
            """
            Diagnostics
              health               check the connection to the server
              no-cert-test         show that the server refuses a client without certificate
              help                 show this list"""
        );
    }

    /**
     * The login proves the password and the signing key. First the Auth server gives a nonce; the user signs it,
     * with a nonce of their own and the server's name, and sends the signature with the password. The key is
     * the one named after the user name (see {@link Signer#defaultFile}).
     */
    private void login()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        var server = client();
        String username = ask("Username");
        var console = System.console();
        String password;
        if (console == null) {
            password = ask("Password");
        } else {
            char[] typed = console.readPassword("Password: ");
            if (typed == null) {
                throw new IOException("No password given");
            }
            password = new String(typed);
        }
        // a failed login also ends the previous session
        role = null;
        userId = null;
        signer = null;
        Signer key = openSigningKey(username);

        var challenge = server.postJson(
            "/auth/challenge",
            json(Map.of("username", username))
        );
        if (challenge.statusCode() != 200) {
            print(challenge);
            return;
        }
        var nonce = JSON.readTree(challenge.body());
        String serverNonce = nonce.path("serverNonce").asText();
        String clientNonce = Signer.newNonce();
        var fields = new java.util.LinkedHashMap<String, String>();
        fields.put("username", username);
        fields.put("password", password);
        fields.put("serverNonce", serverNonce);
        fields.put("clientNonce", clientNonce);
        fields.putAll(
            key.signLogin(
                nonce.path("server").asText(),
                serverNonce,
                clientNonce
            )
        );

        var response = server.postJson("/auth/login", json(fields));
        if (response.statusCode() == 200) {
            var reply = JSON.readTree(response.body());
            if (!key.userId().equals(reply.path("userId").asText())) {
                throw new IOException(
                    "The signing key is not the key of this account"
                );
            }
            role = reply.path("role").asText();
            userId = reply.path("userId").asText();
            signer = key;
        }
        print(response);
    }

    /** Opens the signing key of this user name, asking for its password unless it is given. */
    private Signer openSigningKey(String username)
        throws IOException, GeneralSecurityException
    {
        String password = System.getenv("SIGNING_PASSWORD");
        if (password == null) {
            password = Signer.passwordFromDirectory(username);
        }
        if (password == null) {
            var console = System.console();
            if (console == null) {
                password = ask("Password of the signing key");
            } else {
                char[] typed = console.readPassword(
                    "Password of the signing key: "
                );
                password = typed == null ? "" : new String(typed);
            }
        }
        return Signer.load(
            Signer.defaultFile(username),
            password.toCharArray(),
            null
        );
    }

    private void uploadEvidence()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String caseId = ask("Case id");
        Path file = Path.of(ask("File"));
        if (!Files.isRegularFile(file)) {
            throw new IOException("Not a file: " + file);
        }
        String sha256 = confirmDigest(sha256(file));
        // the examiner signs what they hand in: the file's name, size and hash
        var fields = new java.util.LinkedHashMap<String, String>(
            Map.of("caseId", caseId, "sha256", sha256)
        );
        fields.putAll(
            signer().sign(
                "evidence_transfer",
                orderedMap(
                    "case",
                    caseId,
                    "name",
                    ServerClient.partName(file),
                    "size",
                    String.valueOf(Files.size(file)),
                    "sha256",
                    sha256
                )
            )
        );
        print(client().postFile("/cases/evidence", fields, file));
    }

    /**
     * Asks for the digest of the evidence, filled in with the one computed from the file. The examiner can keep it
     * or enter the one they were given, which must be the same, and then has to confirm it with "yes": it is part
     * of what they sign. Anything else stops the upload before anything is signed or sent.
     */
    private String confirmDigest(String computed) throws IOException {
        String entered = askOptional(
            "SHA-256 of the evidence (Enter to keep, or type the expected one) [" +
                computed +
                "]"
        );
        if (!entered.isEmpty() && !entered.equalsIgnoreCase(computed)) {
            throw new IOException(
                "The digest entered is not the one of this file: nothing was uploaded"
            );
        }
        System.out.println("You are about to sign and upload SHA-256 " + computed);
        if (!ask("Is this digest correct? (yes/no)").equalsIgnoreCase("yes")) {
            throw new IOException("Digest not confirmed: nothing was uploaded");
        }
        return computed;
    }

    /**
     * Fetches an item. The Case Manager checks it first and sends nothing if the check fails; this program then
     * checks again what it received against the case's own record (the SHA-256 and size that read-case shows)
     * before keeping the file, which is never written over an existing one.
     */
    private void downloadEvidence()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String caseId = ask("Case id");
        String evidenceId = ask("Evidence id");
        Path target = Path.of(ask("Save as"));
        if (Files.exists(target)) {
            throw new IOException(target + " already exists");
        }
        var recorded = recordedItem(caseId, evidenceId);

        // the one who takes the file signs for it: which item of which case, and when
        var body = new java.util.LinkedHashMap<String, String>(
            Map.of("caseId", caseId, "evidenceId", evidenceId)
        );
        body.putAll(
            signer().sign(
                "evidence_download",
                orderedMap("case", caseId, "evidence", evidenceId.toLowerCase())
            )
        );
        var response = client().postJsonForBytes("/cases/download", json(body));
        if (response.statusCode() != 200) {
            System.out.println(
                response.statusCode() +
                    " " +
                    new String(
                        response.body(),
                        java.nio.charset.StandardCharsets.UTF_8
                    )
            );
            return;
        }
        byte[] content = response.body();
        String sha256 = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content)
        );
        if (
            !sha256.equals(recorded.path("hash").asText()) ||
            content.length != recorded.path("size_bytes").asLong()
        ) {
            throw new IOException(
                "What arrived does not match the recorded hash and size: not saved"
            );
        }
        Path temporary = Files.createTempFile(
            target.toAbsolutePath().getParent(),
            "evidence",
            ".part"
        );
        try {
            Files.write(temporary, content);
            Files.move(
                temporary,
                target,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            );
        } finally {
            Files.deleteIfExists(temporary);
        }
        System.out.println(
            "200 saved " +
                content.length +
                " bytes to " +
                target +
                ", SHA-256 " +
                sha256 +
                " (the recorded one)"
        );
    }

    private void checkEvidence()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        var fields = Map.of(
            "caseId",
            ask("Case id"),
            "evidenceId",
            ask("Evidence id")
        );
        print(client().postJson("/cases/check", json(fields)));
    }

    /** The case's record of one item, from read-case; fails if the item is not listed. */
    private com.fasterxml.jackson.databind.JsonNode recordedItem(
        String caseId,
        String evidenceId
    ) throws IOException, GeneralSecurityException, InterruptedException {
        var response = client().postJson(
            "/cases/read",
            json(Map.of("caseId", caseId))
        );
        if (response.statusCode() != 200) {
            throw new IOException(
                "read-case answered " +
                    response.statusCode() +
                    " " +
                    response.body()
            );
        }
        for (var item : JSON.readTree(response.body()).path("evidence")) {
            if (evidenceId.equals(item.path("id").asText())) {
                return item;
            }
        }
        throw new IOException(
            "That case lists no evidence with this id (read-case shows them)"
        );
    }

    private void createCase()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        // the Case Manager issues the case number and answers with it
        var fields = Map.of(
            "title",
            ask("Title"),
            "requester",
            ask("Requester")
        );
        print(client().postJson("/cases", json(fields)));
    }

    private void assignCase()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String caseId = ask("Case id");
        String user = ask("User id");
        // the manager signs who gets access to which case
        var fields = new java.util.LinkedHashMap<String, String>(
            Map.of("caseId", caseId, "userId", user)
        );
        fields.putAll(
            signer().sign(
                "case_assignment",
                orderedMap("case", caseId, "user", user)
            )
        );
        print(client().postJson("/cases/assign", json(fields)));
    }

    private void removeCaseAccess()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String caseId = ask("Case id");
        String user = ask("User id");
        var fields = new java.util.LinkedHashMap<String, String>(
            Map.of("caseId", caseId, "userId", user)
        );
        fields.putAll(
            signer().sign(
                "assignment_revocation",
                orderedMap("case", caseId, "user", user)
            )
        );
        print(client().postJson("/cases/remove-access", json(fields)));
    }

    /** Disables or enables an account: the manager signs which one, and the Auth server checks it again. */
    /** The accounts, and for each the serials of the certificates it logged in with: what revoke-certificate needs. */
    private void listAccounts()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        var response = client().postJson("/auth/list-accounts", "{}");
        if (response.statusCode() != 200) {
            print(response);
            return;
        }
        System.out.println("200");
        for (var account : JSON.readTree(response.body()).path("accounts")) {
            System.out.printf(
                "%-10s %-9s %-9s %s%n",
                account.path("username").asText(),
                account.path("role").asText(),
                account.path("disabled").asBoolean() ? "DISABLED" : "active",
                account.path("userId").asText()
            );
            var certificates = account.path("certificates");
            if (certificates.isEmpty()) {
                System.out.println("    no certificate seen yet: the user has not logged in");
            }
            for (var certificate : certificates) {
                System.out.println(
                    "    certificate " +
                        certificate.path("serial").asText() +
                        (certificate.path("revoked").asBoolean() ? "  REVOKED" : "")
                );
            }
        }
    }

    /** The latest audit entries, newest first, and whether the log's hash chain is intact. */
    private void auditLog()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String count = askOptional("How many entries (empty: 20)");
        String caseId = askOptional("Case number (empty: all)");
        var fields = new java.util.LinkedHashMap<String, Object>();
        if (!count.isBlank()) {
            fields.put("limit", Integer.parseInt(count.trim()));
        }
        if (!caseId.isBlank()) {
            fields.put("caseId", caseId.trim());
        }
        var response = client().postJson("/cases/audit", JSON.writeValueAsString(fields));
        if (response.statusCode() != 200) {
            print(response);
            return;
        }
        var result = JSON.readTree(response.body());
        System.out.println(
            "200  hash chain of the audit log: " +
                (result.path("chainIntact").asBoolean() ? "intact" : "BROKEN")
        );
        for (var entry : result.path("entries")) {
            System.out.printf(
                "#%-4s %s  %-18s user %s  %s  from %s  %s%n",
                entry.path("id").asText(),
                entry.path("time").asText().replace('T', ' '),
                entry.path("op").asText(),
                entry.path("userId").asText(),
                entry.path("case").asText().isEmpty() ? "-" : entry.path("case").asText(),
                entry.path("sourceIp").asText(),
                entry.path("detail").asText()
            );
        }
    }

    private void changeAccount(String action, String route)
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String user = ask("User id");
        var fields = new java.util.LinkedHashMap<String, String>(
            Map.of("userId", user)
        );
        fields.putAll(signer().sign(action, orderedMap("user", user)));
        print(client().postJson(route, json(fields)));
    }

    /**
     * Revokes a signing certificate, by its serial number (lower-case hex, as `make pki` prints it). Both the Auth
     * server (which refuses the login) and the Case Manager (which refuses signed actions) keep a list, so the
     * manager signs it once for each. Revoking again is harmless, so a failure of one can simply be repeated.
     */
    private void revokeCertificate()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        String serial = ask("Serial of the certificate (hex, see list-accounts)")
            .toLowerCase(java.util.Locale.ROOT)
            .replaceFirst("^0+(?=.)", "");
        String reason = ask("Reason");
        var auth = new java.util.LinkedHashMap<String, String>(
            Map.of("serial", serial)
        );
        auth.putAll(
            signer().sign(
                "certificate_revocation",
                orderedMap("serial", serial)
            )
        );
        System.out.print("Auth server: ");
        print(client().postJson("/auth/revoke-certificate", json(auth)));
        var cases = new java.util.LinkedHashMap<String, String>(
            Map.of("serial", serial, "reason", reason)
        );
        cases.putAll(
            signer().sign(
                "certificate_revocation",
                orderedMap("serial", serial)
            )
        );
        System.out.print("Case Manager: ");
        print(client().postJson("/cases/revoke-certificate", json(cases)));
    }

    /** Sent with the evidence, so the Case Manager can check that it received the same bytes. */
    private static String sha256(Path file)
        throws IOException, GeneralSecurityException
    {
        var digest = MessageDigest.getInstance("SHA-256");
        try (
            var in = new DigestInputStream(Files.newInputStream(file), digest)
        ) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** The signing key of the logged-in user, opened at login. */
    private Signer signer() throws IOException {
        if (signer == null) {
            throw new IOException("Log in first");
        }
        return signer;
    }

    /** name, value, name, value ... in the given order. */
    private static Map<String, String> orderedMap(String... pairs) {
        var map = new java.util.LinkedHashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    /** One client for the whole run, so the session cookie is kept between commands. */
    private ServerClient client() throws IOException, GeneralSecurityException {
        if (client == null) {
            client = ServerClient.fromEnvironment();
        }
        return client;
    }

    /** Case ids travel only in request bodies, never in URLs, which end up in logs. */
    /** The case, and for a manager who is (or was) assigned to it, by name: the server only knows user ids. */
    private void readCase()
        throws IOException, GeneralSecurityException, InterruptedException
    {
        var response = client().postJson(
            "/cases/read",
            json(Map.of("caseId", ask("Case id")))
        );
        print(response);
        if (response.statusCode() != 200 || !"manager".equals(role)) {
            return;
        }
        var assignments = JSON.readTree(response.body()).path("assignments");
        if (!assignments.isArray()) {
            return;
        }
        var names = namesById();
        System.out.println("Assigned to this case:");
        if (assignments.isEmpty()) {
            System.out.println("  nobody");
        }
        for (var person : assignments) {
            String id = person.path("userId").asText();
            String by = person.path("assignedBy").asText();
            System.out.println(
                "  " +
                    names.getOrDefault(id, "?") + " (" + id + ")  " +
                    (person.path("active").asBoolean()
                        ? "active, since " + when(person.path("assignedAt").asText())
                        : "ENDED " + when(person.path("revokedAt").asText())) +
                    ", assigned by " + names.getOrDefault(by, by)
            );
        }
    }

    /** user id to user name, from list-accounts; empty if it cannot be had. */
    private Map<String, String> namesById() {
        var names = new java.util.HashMap<String, String>();
        try {
            var response = client().postJson("/auth/list-accounts", "{}");
            if (response.statusCode() == 200) {
                for (var account : JSON.readTree(response.body()).path("accounts")) {
                    names.put(
                        account.path("userId").asText(),
                        account.path("username").asText()
                    );
                }
            }
        } catch (IOException | GeneralSecurityException | InterruptedException e) {
            // the ids are shown instead
        }
        return names;
    }

    private static String when(String time) {
        String shown = time.replace('T', ' ');
        return shown.length() > 19 ? shown.substring(0, 19) : shown;
    }

    private String ask(String label) throws IOException {
        System.out.print(label + ": ");
        String line = in.readLine();
        if (line == null || line.isBlank()) {
            throw new IOException(label + " is required");
        }
        return line.trim();
    }

    /** Like {@link #ask}, but an empty answer is allowed. */
    private String askOptional(String label) throws IOException {
        System.out.print(label + ": ");
        String line = in.readLine();
        return line == null ? "" : line.trim();
    }

    private static String json(Map<String, String> fields) throws IOException {
        return JSON.writeValueAsString(fields);
    }

    private void print(HttpResponse<String> response) {
        if (response.statusCode() == 401) {
            role = null;
        }
        System.out.println(response.statusCode() + " " + response.body());
    }
}
