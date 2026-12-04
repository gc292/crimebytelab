package pt.tecnico.sirs.employeeuiserver;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side sessions, indexed by the SHA-256 of the cookie value.
 * In memory for now, so a restart logs everyone out. To be moved to session-database.
 */
final class SessionStore {

    static final Duration IDLE = Duration.ofMinutes(15);
    static final Duration ABSOLUTE = Duration.ofHours(8);

    record Session(String userId, String role, String accessToken, Instant accessExpiresAt,
                   String refreshToken, Instant expiresAt, Instant idleExpiresAt) {

        private boolean expired(Instant now) {
            return !now.isBefore(expiresAt) || !now.isBefore(idleExpiresAt) || !now.isBefore(accessExpiresAt);
        }
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock = Clock.systemUTC();

    /** Always generates a new id: a value chosen or already held by the client is never reused. */
    String create(String userId, String role, String accessToken, Duration accessLifetime, String refreshToken) {
        Instant now = clock.instant();
        sessions.values().removeIf(s -> s.expired(now));

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(hash(id), new Session(userId, role, accessToken, now.plus(accessLifetime),
                refreshToken, now.plus(ABSOLUTE), now.plus(IDLE)));
        return id;
    }

    /** The valid session of a cookie value, with its idle timeout renewed. */
    Optional<Session> find(String id) {
        if (id == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return Optional.ofNullable(sessions.computeIfPresent(hash(id), (key, s) -> s.expired(now) ? null
                : new Session(s.userId(), s.role(), s.accessToken(), s.accessExpiresAt(),
                        s.refreshToken(), s.expiresAt(), now.plus(IDLE))));
    }

    void revoke(String id) {
        if (id != null) {
            sessions.remove(hash(id));
        }
    }

    private static String hash(String id) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(id.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
