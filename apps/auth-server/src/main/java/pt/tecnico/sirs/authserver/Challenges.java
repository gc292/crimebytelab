package pt.tecnico.sirs.authserver;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * The random numbers (nonces) that Auth gives out for a login. Each is good for one attempt, by the user it
 * was asked for, for a minute. One is given for any name, known or not, so that asking does not tell which
 * accounts exist. At most MAX are kept, so that asking over and over cannot use up the memory.
 */
final class Challenges {

    static final Duration LIFETIME = Duration.ofSeconds(60);
    private static final int MAX = 10_000;

    private record Entry(String username, Instant expiresAt) {}

    private final Map<String, Entry> entries = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    Challenges(Clock clock) {
        this.clock = clock;
    }

    /** A new nonce (32 hex digits) for this name, or null if there are too many waiting. */
    synchronized String issue(String username) {
        Instant now = clock.instant();
        entries.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
        if (entries.size() >= MAX) {
            return null;
        }
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String nonce = HexFormat.of().formatHex(bytes);
        entries.put(
            nonce,
            new Entry(username.toLowerCase(Locale.ROOT), now.plus(LIFETIME))
        );
        return nonce;
    }

    /** Uses the nonce up, whatever the answer: a second attempt needs a new one. */
    synchronized boolean consume(String nonce, String username) {
        var entry = entries.remove(nonce);
        return (
            entry != null &&
            clock.instant().isBefore(entry.expiresAt()) &&
            entry.username().equals(username.toLowerCase(Locale.ROOT))
        );
    }
}
