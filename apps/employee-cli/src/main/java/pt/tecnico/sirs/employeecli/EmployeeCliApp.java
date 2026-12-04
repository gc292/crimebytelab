package pt.tecnico.sirs.employeecli;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Map;

/**
 * Interactive command line of the employee.
 * Every command is offered to every user: the Case Manager decides what each role may do.
 */
public class EmployeeCliApp {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
    private ServerClient client;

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
        switch (command) {
            case "" -> { }
            case "help" -> System.out.println("""
                    login            start a session
                    logout           end the session
                    read-case        show a case
                    upload-evidence  add a file to a case
                    create-case      open a new case (manager)
                    assign-case      give a user access to a case (manager)
                    remove-case      remove a case (manager)
                    health           check the connection to the server
                    help             show this list
                    exit             leave the program""");
            case "health" -> print(client().get("/health"));
            case "login" -> login();
            case "logout" -> print(client().postJson("/auth/logout", ""));
            case "read-case" -> print(client().get(casePath()));
            case "upload-evidence" -> uploadEvidence();
            case "create-case" -> createCase();
            case "assign-case" -> assignCase();
            case "remove-case" -> print(client().delete(casePath()));
            default -> System.out.println("Unknown command. Type 'help'.");
        }
    }

    // TODO: challenge-response with the examiner key (POST /auth/challenge), once its messages are defined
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
        print(server.postJson("/auth/login", json(Map.of("username", username, "password", password))));
    }

    private void uploadEvidence() throws IOException, GeneralSecurityException, InterruptedException {
        String path = casePath();
        Path file = Path.of(ask("File"));
        if (!Files.isRegularFile(file)) {
            throw new IOException("Not a file: " + file);
        }
        String name = URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8);
        print(client().postFile(path + "/evidence?name=" + name, file));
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
        String path = casePath();
        var fields = Map.of(
                "userId", ask("User id"),
                "caseRole", ask("Case role (lead, examiner, reviewer)"));
        print(client().postJson(path + "/assignments", json(fields)));
    }

    /** One client for the whole run, so the session cookie is kept between commands. */
    private ServerClient client() throws IOException, GeneralSecurityException {
        if (client == null) {
            client = ServerClient.fromEnvironment();
        }
        return client;
    }

    private String casePath() throws IOException {
        String id = ask("Case id");
        // the same characters the UI server accepts, so the input cannot change the route
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid case id");
        }
        return "/cases/" + id;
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

    private static void print(HttpResponse<String> response) {
        System.out.println(response.statusCode() + " " + response.body());
    }
}
