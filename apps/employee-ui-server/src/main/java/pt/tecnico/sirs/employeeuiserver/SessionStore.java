package pt.tecnico.sirs.employeeuiserver;

import java.io.IOException;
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
 * In memory, so a restart logs everyone out.
 */
final class SessionStore {

    static final Duration IDLE = Duration.ofMinutes(15);
    static final Duration ABSOLUTE = Duration.ofHours(8);

    record Session(
        String userId,
        String role,
        String accessToken,
        Instant accessExpiresAt,
        String refreshToken,
        Instant expiresAt,
        Instant idleExpiresAt,
        Object refreshLock
    ) {
        private boolean expired(Instant now) {
            return !now.isBefore(expiresAt) || !now.isBefore(idleExpiresAt);
        }
    }

    /** A new access token is asked for when the current one has less than this left. */
    private static final Duration RENEW_BEFORE = Duration.ofSeconds(5);

    record Tokens(
        String role,
        String accessToken,
        Duration accessLifetime,
        String refreshToken
    ) {}

    /** Exchanges a refresh token for new tokens; empty if the Auth server refuses it. */
    interface Refresher {
        Optional<Tokens> refresh(String refreshToken)
            throws IOException, InterruptedException;
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    SessionStore() {
        this(Clock.systemUTC());
    }

    SessionStore(Clock clock) {
        this.clock = clock;
    }

    /** Always generates a new id: a value chosen or already held by the client is never reused. */
    String create(
        String userId,
        String role,
        String accessToken,
        Duration accessLifetime,
        String refreshToken
    ) {
        Instant now = clock.instant();
        sessions.values().removeIf(s -> s.expired(now));

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String id = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(bytes);
        sessions.put(
            hash(id),
            new Session(
                userId,
                role,
                accessToken,
                now.plus(accessLifetime),
                refreshToken,
                now.plus(ABSOLUTE),
                now.plus(IDLE),
                new Object()
            )
        );
        return id;
    }

    /** Ends every session of a user, at once (their account was disabled). Returns how many there were. */
    int removeUser(String userId) {
        int before = sessions.size();
        sessions.values().removeIf(s -> s.userId().equals(userId));
        return before - sessions.size();
    }

    /** The valid session of a cookie value, with its idle timeout renewed. */
    Optional<Session> find(String id) {
        if (id == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return Optional.ofNullable(
            sessions.computeIfPresent(hash(id), (key, s) ->
                s.expired(now)
                    ? null
                    : new Session(
                          s.userId(),
                          s.role(),
                          s.accessToken(),
                          s.accessExpiresAt(),
                          s.refreshToken(),
                          s.expiresAt(),
                          now.plus(IDLE),
                          s.refreshLock()
                      )
            )
        );
    }

    /**
     * Like {@link #find}, but renewing the access token first if it is about to expire.
     * The session ends if the Auth server refuses to renew it.
     */
    Optional<Session> findWithFreshToken(String id, Refresher refresher)
        throws IOException, InterruptedException
    {
        var found = find(id);
        if (found.isEmpty()) {
            return found;
        }
        // one request at a time: using a refresh token twice would revoke the login
        synchronized (found.get().refreshLock()) {
            var current = find(id);
            if (
                current.isEmpty() ||
                clock
                    .instant()
                    .plus(RENEW_BEFORE)
                    .isBefore(current.get().accessExpiresAt())
            ) {
                return current;
            }
            var tokens = refresher.refresh(current.get().refreshToken());
            if (tokens.isEmpty()) {
                sessions.remove(hash(id));
                return Optional.empty();
            }
            var next = tokens.get();
            return Optional.ofNullable(
                sessions.computeIfPresent(hash(id), (key, s) ->
                    new Session(
                        s.userId(),
                        next.role(),
                        next.accessToken(),
                        clock.instant().plus(next.accessLifetime()),
                        next.refreshToken(),
                        s.expiresAt(),
                        s.idleExpiresAt(),
                        s.refreshLock()
                    )
                )
            );
        }
    }

    /** Ends the session; returns it, so that its refresh token can be revoked too. */
    Optional<Session> revoke(String id) {
        return id == null
            ? Optional.empty()
            : Optional.ofNullable(sessions.remove(hash(id)));
    }

    private static String hash(String id) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                digest.digest(id.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
