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

    private final BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
    private static final Set<String> MANAGER_ONLY = Set.of("create-case", "assign-case", "remove-case");

    private ServerClient client;
    private String role; // as told at login; null when not logged in

    public static void main(String[] args) throws IOException {
        new EmployeeCliApp().run();
    }

    private void run() throws IOException {
        System.out.println("CrimeByteLab employee CLI. Type 'help' for the commands.");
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
            } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
                System.out.println("Command failed: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void execute(String command) throws IOException, GeneralSecurityException, InterruptedException {
        if (MANAGER_ONLY.contains(command) && role != null && !role.equals("manager")) {
            System.out.println("Not allowed: only a manager can use " + command);
            return;
        }
        switch (command) {
            case "" -> { }
            case "help" -> System.out.println("""
                    login            start a session
                    logout           end the session
                    list-cases       list your active cases (managers: all of them)
                    read-case        show a case
                    upload-evidence  add a file to a case
                    create-case      open a new case (manager)
                    assign-case      give a user access to a case (manager)
                    remove-case      remove a user's access to a case (manager)
                    no-cert-test     show that the server refuses a client without certificate
                    health           check the connection to the server
                    help             show this list
                    exit             leave the program""");
            case "health" -> print(client().get("/health"));
            case "no-cert-test" -> client().tryWithoutCertificate();
            case "login" -> login();
            case "logout" -> {
                print(client().postJson("/auth/logout", ""));
                role = null;
            }
            case "list-cases" -> print(client().postJson("/cases/list", ""));
            case "read-case" -> postCaseId("/cases/read");
            case "upload-evidence" -> uploadEvidence();
            case "create-case" -> createCase();
            case "assign-case" -> assignCase();
            case "remove-case" -> removeCase();
            default -> System.out.println("Unknown command. Type 'help'.");
        }
    }

    private void login() throws IOException, GeneralSecurityException, InterruptedException {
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
        var response = server.postJson("/auth/login", json(Map.of("username", username, "password", password)));
        // a failed login also ends the previous session
        role = response.statusCode() == 200 ? JSON.readTree(response.body()).path("role").asText() : null;
        print(response);
    }

    private void uploadEvidence() throws IOException, GeneralSecurityException, InterruptedException {
        String caseId = ask("Case id");
        Path file = Path.of(ask("File"));
        if (!Files.isRegularFile(file)) {
            throw new IOException("Not a file: " + file);
        }
        var fields = Map.of("caseId", caseId, "sha256", sha256(file));
        print(client().postFile("/cases/evidence", fields, file));
    }

    private void createCase() throws IOException, GeneralSecurityException, InterruptedException {
        var fields = Map.of(
                "number", ask("Case number"),
                "title", ask("Title"),
                "requester", ask("Requester"));
        print(client().postJson("/cases", json(fields)));
    }

    // TODO: sign the assignment with the manager's key (docs/DESIGN.md, signed actions)
    private void assignCase() throws IOException, GeneralSecurityException, InterruptedException {
        var fields = Map.of(
                "caseId", ask("Case id"),
                "userId", ask("User id"),
                "caseRole", ask("Case role (lead, examiner, reviewer)"));
        print(client().postJson("/cases/assign", json(fields)));
    }

    private void removeCase() throws IOException, GeneralSecurityException, InterruptedException {
        var fields = Map.of("caseId", ask("Case id"), "userId", ask("User id"));
        print(client().postJson("/cases/remove", json(fields)));
    }

    /** Sent with the evidence, so the Case Manager can check that it received the same bytes. */
    private static String sha256(Path file) throws IOException, GeneralSecurityException {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** One client for the whole run, so the session cookie is kept between commands. */
    private ServerClient client() throws IOException, GeneralSecurityException {
        if (client == null) {
            client = ServerClient.fromEnvironment();
        }
        return client;
    }

    /** Case ids travel only in request bodies, never in URLs, which end up in logs. */
    private void postCaseId(String route) throws IOException, GeneralSecurityException, InterruptedException {
        String body = json(Map.of("caseId", ask("Case id")));
        print(client().postJson(route, body));
    }

    private String ask(String label) throws IOException {
        System.out.print(label + ": ");
        String line = in.readLine();
        if (line == null || line.isBlank()) {
            throw new IOException(label + " is required");
        }
        return line.trim();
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
