package pt.tecnico.sirs.authserver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a restart must not forget: which accounts a manager disabled and which certificates were revoked.
 * (Accounts, sessions and refresh tokens are in memory, so a restart ends every session, but it must never
 * make a revoked certificate or a disabled account work again.) Kept in a small JSON file,
 * AUTH_STATE_FILE (default /var/lib/crimebytelab/auth-state.json), replaced as a whole on every change.
 */
final class AuthState {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;
    private final Set<String> disabled = new TreeSet<>();
    private final Set<String> revoked = new TreeSet<>();

    private AuthState(Path file) {
        this.file = file;
    }

    static AuthState fromEnvironment() {
        var state = new AuthState(
            Path.of(
                System.getenv().getOrDefault(
                    "AUTH_STATE_FILE",
                    "/var/lib/crimebytelab/auth-state.json"
                )
            )
        );
        try {
            if (Files.isRegularFile(state.file)) {
                JsonNode json = JSON.readTree(Files.readAllBytes(state.file));
                json.path("disabled").forEach(id ->
                    state.disabled.add(id.asText())
                );
                json.path("revoked").forEach(serial ->
                    state.revoked.add(serial.asText())
                );
            }
        } catch (IOException e) {
            // starting with an empty list would silently un-revoke everything
            throw new IllegalStateException("Cannot read " + state.file, e);
        }
        return state;
    }

    synchronized boolean isDisabled(String userId) {
        return disabled.contains(userId);
    }

    synchronized boolean isRevoked(String serial) {
        return revoked.contains(serial);
    }

    /** Returns whether anything changed. */
    synchronized boolean setDisabled(
        String userId,
        boolean value
    ) throws IOException {
        boolean changed = value
            ? disabled.add(userId)
            : disabled.remove(userId);
        if (changed) {
            save();
        }
        return changed;
    }

    /** Returns false if the certificate was already revoked. */
    synchronized boolean revoke(String serial) throws IOException {
        boolean added = revoked.add(serial);
        if (added) {
            save();
        }
        return added;
    }

    private void save() throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(
            file.toAbsolutePath().getParent(),
            "auth-state",
            ".tmp"
        );
        try {
            Files.write(
                temporary,
                JSON.writeValueAsBytes(
                    Map.of("disabled", disabled, "revoked", revoked)
                )
            );
            Files.move(
                temporary,
                file,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            );
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
