package pt.tecnico.sirs.casemanagerserver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class EvidenceMacTest {

    final EvidenceMac mac = new EvidenceMac(new byte[32]);
    final UUID c = UUID.randomUUID(),
        e = UUID.randomUUID(),
        u = UUID.randomUUID();
    final byte[] hash = new byte[32];

    @Test
    void matchesItsOwnRow() {
        assertTrue(
            mac.matches(
                mac.compute(c, e, "a.bin", 10, hash, u),
                c,
                e,
                "a.bin",
                10,
                hash,
                u
            )
        );
    }

    @Test
    void anyChangedFieldBreaksIt() {
        byte[] stored = mac.compute(c, e, "a.bin", 10, hash, u);
        byte[] otherHash = new byte[32];
        otherHash[1] = 1;
        assertFalse(
            mac.matches(stored, UUID.randomUUID(), e, "a.bin", 10, hash, u)
        );
        assertFalse(
            mac.matches(stored, c, UUID.randomUUID(), "a.bin", 10, hash, u)
        );
        assertFalse(mac.matches(stored, c, e, "b.bin", 10, hash, u));
        assertFalse(mac.matches(stored, c, e, "a.bin", 11, hash, u));
        assertFalse(mac.matches(stored, c, e, "a.bin", 10, otherHash, u));
        assertFalse(
            mac.matches(stored, c, e, "a.bin", 10, hash, UUID.randomUUID())
        );
    }

    @Test
    void otherKeyGivesOtherMac() {
        byte[] key = new byte[32];
        key[0] = 1;
        assertFalse(
            new EvidenceMac(key).matches(
                mac.compute(c, e, "a.bin", 10, hash, u),
                c,
                e,
                "a.bin",
                10,
                hash,
                u
            )
        );
    }
}
