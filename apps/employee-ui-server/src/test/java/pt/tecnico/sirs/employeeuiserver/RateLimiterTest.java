package pt.tecnico.sirs.employeeuiserver;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    @Test
    void limitsArePerAddressAndResetExactlyAtTheWindowBoundary() {
        var clock = new SessionStoreTest.TestClock();
        var limiter = new RateLimiter(10, Duration.ofMinutes(1), clock);
        for (int i = 0; i < 10; i++) {
            assertTrue(limiter.allow("employee"));
        }
        assertFalse(limiter.allow("employee"));
        assertTrue(limiter.allow("other-employee"));
        clock.now = clock.now.plusSeconds(60).minusNanos(1);
        assertFalse(limiter.allow("employee"));
        clock.now = clock.now.plusNanos(1);
        assertTrue(limiter.allow("employee"));
    }
}
