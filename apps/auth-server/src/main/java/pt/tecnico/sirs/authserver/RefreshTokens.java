package pt.tecnico.sirs.authserver;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Refresh tokens: random 256-bit values, of which only the SHA-256 is kept.
 * Each is used once and replaced by the next one of its family (one family per login).
 * Presenting a used one means it was copied, so the whole family is revoked.
 * A family expires a fixed time after the login, however often it is refreshed.
 */
final class RefreshTokens {

    record Rotated(UserStore.User user, String token) {}

    private record Entry(
        UserStore.User user,
        String serial, // of the certificate the login was signed with
        UUID family,
        Instant expiresAt,
        boolean used
    ) {}

    private final Map<String, Entry> entries = new HashMap<>(); // by hash of the token
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Duration lifetime;

    RefreshTokens(Clock clock, Duration lifetime) {
        this.clock = clock;
        this.lifetime = lifetime;
    }

    synchronized String start(UserStore.User user, String serial) {
        Instant now = clock.instant();
        entries.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
        return add(
            new Entry(user, serial, UUID.randomUUID(), now.plus(lifetime), false)
        );
    }

    synchronized Optional<Rotated> rotate(String token) {
        var entry = entries.get(hash(token));
        if (entry == null || !clock.instant().isBefore(entry.expiresAt())) {
            return Optional.empty();
        }
        if (entry.used()) {
            System.out.println(
                "WARNING: refresh token reused, session of " +
                    entry.user().username() +
                    " revoked"
            );
            revokeFamily(entry.family());
            return Optional.empty();
        }
        entries.put(
            hash(token),
            new Entry(
                entry.user(),
                entry.serial(),
                entry.family(),
                entry.expiresAt(),
                true
            )
        );
        return Optional.of(
            new Rotated(
                entry.user(),
                add(
                    new Entry(
                        entry.user(),
                        entry.serial(),
                        entry.family(),
                        entry.expiresAt(),
                        false
                    )
                )
            )
        );
    }

    /** Ends the login this token belongs to; the user it was of, if it was known. */
    synchronized Optional<UserStore.User> revoke(String token) {
        var entry = entries.get(hash(token));
        if (entry == null) {
            return Optional.empty();
        }
        revokeFamily(entry.family());
        return Optional.of(entry.user());
    }

    /** Ends every login of a user, for example when their account is disabled. */
    synchronized void revokeUser(String userId) {
        entries.values().removeIf(entry -> entry.user().id().equals(userId));
    }

    /** Ends every login of whoever logged in with this certificate; returns their user ids. */
    synchronized Set<String> revokeSerial(String serial) {
        Set<String> users = new TreeSet<>();
        entries.values().forEach(entry -> {
            if (serial.equals(entry.serial())) {
                users.add(entry.user().id());
            }
        });
        users.forEach(this::revokeUser);
        return users;
    }

    private void revokeFamily(UUID family) {
        entries.values().removeIf(entry -> entry.family().equals(family));
    }

    private String add(Entry entry) {
        var bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(bytes);
        entries.put(hash(token), entry);
        return token;
    }

    private static String hash(String token) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                digest.digest(token.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
