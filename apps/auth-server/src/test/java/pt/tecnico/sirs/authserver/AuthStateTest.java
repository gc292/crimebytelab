package pt.tecnico.sirs.authserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthStateTest {

    @Test
    void whatAManagerNeedsSurvivesARestart(@TempDir Path dir) throws IOException {
        var file = dir.resolve("state.json");
        var state = AuthState.load(file);
        state.seen("charlie", "aa");
        state.seen("charlie", "bb"); // a reissued certificate
        state.seen("charlie", "aa"); // the old one again: it becomes the latest
        state.seen("charlie", "aa"); // nothing new
        state.setDisabled("bob", true);
        state.revoke("bb");

        var again = AuthState.load(file);
        assertEquals(List.of("bb", "aa"), again.serialsOf("charlie"));
        assertEquals(List.of(), again.serialsOf("nobody"));
        assertTrue(again.isDisabled("bob"));
        assertTrue(again.isRevoked("bb"));
    }
}
