package pt.tecnico.sirs.casemanagerserver;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvidenceStoreTest {

    @TempDir
    Path dir;

    EvidenceStore store;
    byte[] key = new byte[32],
        content = new byte[100_000],
        hash;
    UUID caseId = UUID.randomUUID(),
        id = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        var random = new SecureRandom();
        random.nextBytes(key);
        random.nextBytes(content);
        hash = MessageDigest.getInstance("SHA-256").digest(content);
        store = new EvidenceStore(dir);
        assertEquals(
            content.length,
            store
                .store(new ByteArrayInputStream(content), key, caseId, id, hash)
                .getAsLong()
        );
    }

    @Test
    void roundTrip() throws Exception {
        assertArrayEquals(content, store.read(id, key, caseId, hash));
    }

    @Test
    void fileOnDiskIsNotPlaintext() throws Exception {
        byte[] file = Files.readAllBytes(
            dir.resolve(Files.list(dir).findFirst().get().getFileName())
        );
        assertNotEquals(-1, file.length);
        assertFalse(
            new String(
                file,
                java.nio.charset.StandardCharsets.ISO_8859_1
            ).contains(
                new String(
                    content,
                    0,
                    32,
                    java.nio.charset.StandardCharsets.ISO_8859_1
                )
            )
        );
    }

    @Test
    void wrongHashIsNotStored() throws Exception {
        var other = UUID.randomUUID();
        byte[] bad = hash.clone();
        bad[0] ^= 1;
        assertTrue(
            store
                .store(
                    new ByteArrayInputStream(content),
                    key,
                    caseId,
                    other,
                    bad
                )
                .isEmpty()
        );
        assertThrows(java.io.IOException.class, () ->
            store.read(other, key, caseId, bad)
        );
    }

    @Test
    void changedFileIsDetected() throws Exception {
        Path file = Files.list(dir).findFirst().get();
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length / 2] ^= 1;
        Files.write(file, bytes);
        assertThrows(GeneralSecurityException.class, () ->
            store.read(id, key, caseId, hash)
        );
    }

    @Test
    void fileMovedToAnotherItemOrCaseIsDetected() {
        assertThrows(GeneralSecurityException.class, () ->
            store.read(id, key, UUID.randomUUID(), hash)
        );
        byte[] other = hash.clone();
        other[0] ^= 1;
        assertThrows(GeneralSecurityException.class, () ->
            store.read(id, key, caseId, other)
        );
    }

    @Test
    void wrongKeyIsDetected() {
        byte[] other = key.clone();
        other[0] ^= 1;
        assertThrows(GeneralSecurityException.class, () ->
            store.read(id, other, caseId, hash)
        );
    }

    @Test
    void truncatedFileIsDetected() throws Exception {
        Files.write(Files.list(dir).findFirst().get(), new byte[5]);
        assertThrows(GeneralSecurityException.class, () ->
            store.read(id, key, caseId, hash)
        );
    }
}
