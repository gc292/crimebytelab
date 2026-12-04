package pt.tecnico.sirs.employeecli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.security.GeneralSecurityException;

/** Interactive command line of the employee. */
public class EmployeeCliApp {

    public static void main(String[] args) throws IOException {
        var in = new BufferedReader(new InputStreamReader(System.in));
        ServerClient client = null;

        System.out.println("CrimeByteLab employee CLI. Type 'help' for the commands.");
        while (true) {
            System.out.print("> ");
            String line = in.readLine();
            if (line == null) {
                return;
            }
            switch (line.trim()) {
                case "" -> { }
                case "help" -> System.out.println("""
                        health  check the connection to the server
                        help    show this list
                        exit    leave the program""");
                case "health" -> {
                    try {
                        if (client == null) {
                            client = ServerClient.fromEnvironment();
                        }
                        var response = client.get("/health");
                        System.out.println(response.statusCode() + " " + response.body());
                    } catch (IOException | GeneralSecurityException e) {
                        System.out.println("Request failed: " + e);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                case "exit" -> {
                    return;
                }
                default -> System.out.println("Unknown command. Type 'help'.");
            }
        }
    }
}
