package pt.tecnico.sirs.casemanagerserver;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.OptionalLong;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Evidence files, one per item, in EVIDENCE_DIR (/var/lib/crimebytelab/evidence).
 * A file is a 12-byte IV followed by the AES-256-GCM ciphertext and tag, under the key of
 * the case. The additional data "caseUUID|evidenceUUID|sha256hex" ties it to its case, its
 * database row and its digest: changing any of them makes decryption fail.
 */
final class EvidenceStore {

    private static final int IV_BYTES = 12;

    private final Path directory;
    private final SecureRandom random = new SecureRandom();

    EvidenceStore(Path directory) {
        this.directory = directory;
    }

    static EvidenceStore fromEnvironment() {
        var directory = Path.of(
            System.getenv().getOrDefault(
                "EVIDENCE_DIR",
                "/var/lib/crimebytelab/evidence"
            )
        );
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create " + directory, e);
        }
        return new EvidenceStore(directory);
    }

    /**
     * Encrypts the content to disk. Empty, and nothing kept, if its SHA-256 is not the
     * expected one; otherwise its size.
     */
    OptionalLong store(
        InputStream content,
        byte[] key,
        UUID caseId,
        UUID evidenceId,
        byte[] expectedHash
    ) throws IOException, GeneralSecurityException {
        var iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
            Cipher.ENCRYPT_MODE,
            new SecretKeySpec(key, "AES"),
            new GCMParameterSpec(128, iv)
        );
        cipher.updateAAD(
            (
                caseId +
                "|" +
                evidenceId +
                "|" +
                HexFormat.of().formatHex(expectedHash)
            ).getBytes(StandardCharsets.US_ASCII)
        );
        var digest = MessageDigest.getInstance("SHA-256");

        Path file = file(evidenceId);
        boolean keep = false;
        long size = 0;
        try (
            var out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)
        ) {
            out.write(iv);
            var buffer = new byte[64 * 1024];
            for (int read; (read = content.read(buffer)) != -1; ) {
                digest.update(buffer, 0, read);
                size += read;
                byte[] encrypted = cipher.update(buffer, 0, read);
                if (encrypted != null) {
                    out.write(encrypted);
                }
            }
            out.write(cipher.doFinal());
            keep = MessageDigest.isEqual(digest.digest(), expectedHash);
        } finally {
            if (!keep) {
                Files.deleteIfExists(file);
            }
        }
        return keep ? OptionalLong.of(size) : OptionalLong.empty();
    }

    /**
     * The decrypted content of an item. Fails if the file is missing, or was changed in any way, or does not
     * belong to this case, item and hash (AES-GCM checks the tag, with those as additional data). The whole
     * file is held in memory, so that no byte is released before the tag has been checked.
     */
    byte[] read(UUID evidenceId, byte[] key, UUID caseId, byte[] expectedHash)
        throws IOException, GeneralSecurityException
    {
        byte[] file = Files.readAllBytes(file(evidenceId));
        if (file.length < IV_BYTES + 16) {
            throw new GeneralSecurityException("the file is too short");
        }
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
            Cipher.DECRYPT_MODE,
            new SecretKeySpec(key, "AES"),
            new GCMParameterSpec(128, file, 0, IV_BYTES)
        );
        cipher.updateAAD(
            (
                caseId +
                "|" +
                evidenceId +
                "|" +
                HexFormat.of().formatHex(expectedHash)
            ).getBytes(StandardCharsets.US_ASCII)
        );
        return cipher.doFinal(file, IV_BYTES, file.length - IV_BYTES);
    }

    void delete(UUID evidenceId) throws IOException {
        Files.deleteIfExists(file(evidenceId));
    }

    private Path file(UUID evidenceId) {
        return directory.resolve(evidenceId.toString());
    }
}
