package pt.tecnico.sirs.employeeuiserver;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** Allows each client a fixed number of attempts per time window. Kept in memory. */
final class RateLimiter {

    private record Window(Instant end, int attempts) {}

    private final Map<String, Window> windows = new HashMap<>();
    private final int limit;
    private final Duration length;
    private final Clock clock;

    RateLimiter(int limit, Duration length, Clock clock) {
        this.limit = limit;
        this.length = length;
        this.clock = clock;
    }

    synchronized boolean allow(String client) {
        Instant now = clock.instant();
        windows.values().removeIf(window -> !now.isBefore(window.end()));
        var window = windows.getOrDefault(
            client,
            new Window(now.plus(length), 0)
        );
        if (window.attempts() >= limit) {
            return false;
        }
        windows.put(client, new Window(window.end(), window.attempts() + 1));
        return true;
    }
}
