package pt.tecnico.sirs.authserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RefreshTokensTest {

    private final UserStore.User bob = new UserStore.User("b", "bob", "manager");
    private final UserStore.User charlie = new UserStore.User("c", "charlie", "examiner");

    @Test
    void revokingACertificateEndsTheLoginsMadeWithIt() {
        var tokens = new RefreshTokens(Clock.systemUTC(), Duration.ofHours(1));
        String charlieToken = tokens.start(charlie, "aa");
        String bobToken = tokens.start(bob, "bb");

        assertEquals(Set.of("c"), tokens.revokeSerial("aa"));
        assertTrue(tokens.rotate(charlieToken).isEmpty(), "charlie's login must be over");
        assertTrue(tokens.rotate(bobToken).isPresent(), "bob's login is not touched");
        assertEquals(Set.of(), tokens.revokeSerial("ff"));
    }
}
