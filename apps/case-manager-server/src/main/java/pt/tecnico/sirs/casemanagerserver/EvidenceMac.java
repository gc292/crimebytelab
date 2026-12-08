package pt.tecnico.sirs.casemanagerserver;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The HMAC-SHA256 stored with each evidence item. It covers what the database row says about the
 * item: its case, id, name, size, content hash and who acquired it. AES-GCM already ties the stored
 * file to its case, id and hash, but not to the name, the size or the acquirer; this closes that gap,
 * so changing those fields in the database is detected, and changing them together with the hash is
 * too, because the key is not in the database. The key is a file of 32 bytes: HMAC_KEY_FILE, or
 * hmac.key in TLS_DIR.
 */
final class EvidenceMac {

    private static final int KEY_BYTES = 32;

    private final byte[] key;

    EvidenceMac(byte[] key) {
        this.key = key;
    }

    static EvidenceMac fromEnvironment() {
        var env = System.getenv();
        Path file = env.containsKey("HMAC_KEY_FILE")
            ? Path.of(env.get("HMAC_KEY_FILE"))
            : Path.of(
                  env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls"),
                  "hmac.key"
              );
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length != KEY_BYTES) {
                throw new IllegalStateException(
                    file + " must hold " + KEY_BYTES + " bytes"
                );
            }
            return new EvidenceMac(bytes);
        } catch (IOException e) {
            throw new IllegalStateException(
                "Cannot read the evidence HMAC key " + file,
                e
            );
        }
    }

    byte[] compute(
        UUID caseId,
        UUID evidenceId,
        String name,
        long size,
        byte[] sha256,
        UUID acquiredBy
    ) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            // every part with its length in front, so two different rows never give the same input
            for (byte[] part : new byte[][] {
                text(caseId.toString()),
                text(evidenceId.toString()),
                text(name),
                ByteBuffer.allocate(8).putLong(size).array(),
                sha256,
                text(acquiredBy.toString()),
            }) {
                mac.update(ByteBuffer.allocate(4).putInt(part.length).array());
                mac.update(part);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean matches(
        byte[] stored,
        UUID caseId,
        UUID evidenceId,
        String name,
        long size,
        byte[] sha256,
        UUID acquiredBy
    ) {
        return (
            stored != null &&
            MessageDigest.isEqual(
                stored,
                compute(caseId, evidenceId, name, size, sha256, acquiredBy)
            )
        );
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
