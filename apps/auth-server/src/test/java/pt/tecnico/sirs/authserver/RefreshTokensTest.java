package pt.tecnico.sirs.authserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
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
    @Test
    void reuseRevokesTheWholeFamilyButNotOtherLogins() {
        var tokens = new RefreshTokens(Clock.systemUTC(), Duration.ofHours(1));
        String first = tokens.start(bob, "aa");
        String independent = tokens.start(bob, "aa");
        String second = tokens.rotate(first).orElseThrow().token();
        String third = tokens.rotate(second).orElseThrow().token();

        assertTrue(tokens.rotate(first).isEmpty());
        assertTrue(tokens.rotate(second).isEmpty());
        assertTrue(tokens.rotate(third).isEmpty());
        assertTrue(tokens.rotate(independent).isPresent());
    }

    @Test
    void logoutRevokesEveryTokenOfThatLogin() {
        var tokens = new RefreshTokens(Clock.systemUTC(), Duration.ofHours(1));
        String first = tokens.start(bob, "aa");
        String second = tokens.rotate(first).orElseThrow().token();

        assertEquals(bob, tokens.revoke(second).orElseThrow());
        assertTrue(tokens.rotate(first).isEmpty());
        assertTrue(tokens.rotate(second).isEmpty());
        assertTrue(tokens.revoke(second).isEmpty());
    }

    @Test
    void rotationDoesNotExtendTheAbsoluteLifetime() {
        var start = Instant.parse("2026-12-16T12:00:00Z");
        var clock = new AtomicReference<>(start);
        Clock controlled = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return clock.get();
            }
        };
        var tokens = new RefreshTokens(controlled, Duration.ofHours(1));
        String first = tokens.start(bob, "aa");
        clock.set(start.plus(Duration.ofHours(1)).minusNanos(1));
        String second = tokens.rotate(first).orElseThrow().token();
        clock.set(start.plus(Duration.ofHours(1)));
        assertTrue(tokens.rotate(second).isEmpty());
        assertTrue(tokens.rotate("unknown").isEmpty());
    }
}
