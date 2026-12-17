package pt.tecnico.sirs.employeeuiserver;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SessionStoreTest {

    private static final Instant START = Instant.parse("2026-12-16T12:00:00Z");
    private final TestClock clock = new TestClock();
    private final SessionStore sessions = new SessionStore(clock);

    private String login(Duration lifetime) {
        return sessions.create("bob", "manager", "access", lifetime, "refresh");
    }

    @Test
    void idleExpiresExactlyAtTheBoundary() {
        String id = login(Duration.ofHours(1));
        clock.now = START.plus(SessionStore.IDLE);
        assertTrue(sessions.find(id).isEmpty());
    }

    @Test
    void activityRenewsIdleButCannotExtendAbsoluteExpiry() {
        String id = login(Duration.ofHours(1));
        for (int minute = 14; minute < 480; minute += 14) {
            clock.now = START.plusSeconds(minute * 60L);
            assertTrue(sessions.find(id).isPresent());
        }
        clock.now = START.plus(SessionStore.ABSOLUTE).minusNanos(1);
        assertTrue(sessions.find(id).isPresent());
        clock.now = START.plus(SessionStore.ABSOLUTE);
        assertTrue(sessions.find(id).isEmpty());
    }

    @Test
    void logoutInvalidatesTheOldCookieAndIdsAreNeverReused() {
        String first = login(Duration.ofHours(1));
        String second = login(Duration.ofHours(1));
        assertNotEquals(first, second);
        assertTrue(sessions.revoke(first).isPresent());
        assertTrue(sessions.find(first).isEmpty());
        assertTrue(sessions.find(second).isPresent());
        assertTrue(sessions.find(null).isEmpty());
        assertTrue(sessions.find("unknown").isEmpty());
    }

    @Test
    void refreshHappensAtFiveSecondsRemainingAndOnlyOnce() throws Exception {
        String id = login(Duration.ofSeconds(60));
        var calls = new AtomicInteger();
        SessionStore.Refresher refresh = token -> {
            assertEquals("refresh", token);
            calls.incrementAndGet();
            return Optional.of(
                new SessionStore.Tokens(
                    "manager",
                    "new-access",
                    Duration.ofSeconds(60),
                    "new-refresh"
                )
            );
        };
        clock.now = START.plusSeconds(55).minusNanos(1);
        assertEquals(
            "access",
            sessions.findWithFreshToken(id, refresh).orElseThrow().accessToken()
        );
        assertEquals(0, calls.get());
        clock.now = START.plusSeconds(55);
        assertEquals(
            "new-access",
            sessions.findWithFreshToken(id, refresh).orElseThrow().accessToken()
        );
        assertEquals(
            "new-refresh",
            sessions.findWithFreshToken(id, refresh).orElseThrow().refreshToken()
        );
        assertEquals(1, calls.get());
    }

    @Test
    void refusedRefreshEndsTheSession() throws Exception {
        String id = login(Duration.ofSeconds(5));
        assertTrue(
            sessions.findWithFreshToken(id, token -> Optional.empty()).isEmpty()
        );
        assertTrue(sessions.find(id).isEmpty());
    }

    @Test
    void concurrentRequestsShareOneRefresh() throws Exception {
        String id = login(Duration.ofSeconds(5));
        var calls = new AtomicInteger();
        var start = new CountDownLatch(1);
        SessionStore.Refresher refresh = token -> {
            calls.incrementAndGet();
            return Optional.of(
                new SessionStore.Tokens(
                    "manager",
                    "new-access",
                    Duration.ofMinutes(10),
                    "new-refresh"
                )
            );
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return sessions
                    .findWithFreshToken(id, refresh)
                    .orElseThrow()
                    .accessToken();
            });
            var second = executor.submit(() -> {
                start.await();
                return sessions
                    .findWithFreshToken(id, refresh)
                    .orElseThrow()
                    .accessToken();
            });
            start.countDown();
            assertEquals("new-access", first.get(5, TimeUnit.SECONDS));
            assertEquals("new-access", second.get(5, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        }
    }

    static final class TestClock extends Clock {

        Instant now = START;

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
            return now;
        }
    }
}
