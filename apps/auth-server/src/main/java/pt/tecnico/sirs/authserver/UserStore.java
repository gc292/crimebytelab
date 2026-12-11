package pt.tecnico.sirs.authserver;

import at.favre.lib.crypto.bcrypt.BCrypt;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The accounts, with bcrypt hashes (cost 12) of their passwords.
 * Both demonstration accounts have the password "test"; not for a real deployment.
 *
 * Wrong passwords delay the account, without ever locking it for good: after 3 failures
 * the next attempt is only considered 1 s later, then 2 s, 4 s... up to 5 minutes.
 */
final class UserStore {

    record User(String id, String username, String role) {}

    private static final int FREE_FAILURES = 3;
    private static final Duration MAX_DELAY = Duration.ofMinutes(5);
    private static final int MAX_PASSWORD_BYTES = 72; // bcrypt ignores the rest

    private static final class Account {

        final User user;
        final String passwordHash;
        int failures;
        Instant lockedUntil = Instant.MIN;

        Account(String id, String username, String role, String passwordHash) {
            this.user = new User(id, username, role);
            this.passwordHash = passwordHash;
        }
    }

    // the ids are the ones the case database knows
    private final Map<String, Account> accounts = Map.of(
        "bob",
        new Account(
            "22222222-2222-4222-8222-222222222222",
            "bob",
            "manager",
            "$2a$12$wjiYv7tnydXEYuualIRSJeiELucRp7LBqqc.UhWOPsm8/ebT59ife"
        ),
        "charlie",
        new Account(
            "33333333-3333-4333-8333-333333333333",
            "charlie",
            "examiner",
            "$2a$12$Rn1rmK5CeMu9Ttt5i.yUQOOzSJ3il64PIsJDLLPnNVpJ9ExtF649S"
        )
    );

    // checked for unknown users, so that they take as long to refuse as known ones
    private static final String DUMMY_HASH =
        "$2a$12$BIABDJUF4VO9RLJVYlMESuZzswfdu1ZSOb5NeXk8CkZ8p9ye/cAtW";

    private final Clock clock;
    private final AuthState state;

    UserStore(Clock clock, AuthState state) {
        this.clock = clock;
        this.state = state;
    }

    Optional<User> findById(String id) {
        return accounts
            .values()
            .stream()
            .map(account -> account.user)
            .filter(user -> user.id().equals(id))
            .findFirst();
    }

    /** Every account, by user name. Nothing secret: no hashes. */
    java.util.List<User> all() {
        return accounts
            .values()
            .stream()
            .map(account -> account.user)
            .sorted(java.util.Comparator.comparing(User::username))
            .toList();
    }

    /** The account of this user name, without checking any password. */
    Optional<User> find(String username) {
        var account = accounts.get(username.toLowerCase(Locale.ROOT));
        return account == null ? Optional.empty() : Optional.of(account.user);
    }

    boolean isDisabled(String userId) {
        return state.isDisabled(userId);
    }

    Optional<User> authenticate(String username, String password) {
        var account = accounts.get(username.toLowerCase(Locale.ROOT));
        boolean usable =
            password.getBytes(StandardCharsets.UTF_8).length <=
            MAX_PASSWORD_BYTES;
        String candidate = usable ? password : "";
        if (account == null) {
            matches(candidate, DUMMY_HASH);
            return Optional.empty();
        }
        // one attempt at a time per account, so parallel guesses cannot dodge the delay
        synchronized (account) {
            boolean correct =
                matches(candidate, account.passwordHash) && usable;
            Instant now = clock.instant();
            if (now.isBefore(account.lockedUntil)) {
                return Optional.empty();
            }
            if (correct) {
                account.failures = 0;
                // a disabled account answers like a wrong password, after the same work
                return state.isDisabled(account.user.id())
                    ? Optional.empty()
                    : Optional.of(account.user);
            }
            account.failures++;
            if (account.failures >= FREE_FAILURES) {
                var delay = Duration.ofSeconds(
                    1L << Math.min(account.failures - FREE_FAILURES, 20)
                );
                account.lockedUntil = now.plus(
                    delay.compareTo(MAX_DELAY) < 0 ? delay : MAX_DELAY
                );
            }
            return Optional.empty();
        }
    }

    private static boolean matches(String password, String hash) {
        return BCrypt.verifyer().verify(password.toCharArray(), hash).verified;
    }
}
