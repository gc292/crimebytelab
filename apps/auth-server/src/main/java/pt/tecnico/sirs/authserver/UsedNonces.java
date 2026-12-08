package pt.tecnico.sirs.authserver;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import pt.tecnico.sirs.common.StatementVerifier;

/**
 * The nonces of the signed commands already carried out. A statement is only accepted while it is recent, so a
 * nonce only has to be remembered for twice that long: after that, the statement itself is refused as old.
 */
final class UsedNonces {

    private final Map<String, Instant> used = new HashMap<>();
    private final Clock clock;

    UsedNonces(Clock clock) {
        this.clock = clock;
    }

    /** True the first time a nonce is seen. */
    synchronized boolean firstUse(byte[] nonce) {
        Instant now = clock.instant();
        used.values().removeIf(seen ->
            now.isAfter(seen.plus(StatementVerifier.FRESHNESS.multipliedBy(2)))
        );
        return (
            used.putIfAbsent(java.util.HexFormat.of().formatHex(nonce), now) ==
            null
        );
    }
}
