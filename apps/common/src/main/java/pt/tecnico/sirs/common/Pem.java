package pt.tecnico.sirs.common;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Reads the RSA keys of the access tokens, in PEM files.
 * The environment variable names the file; if it is not set, the file is looked for in TLS_DIR.
 */
public final class Pem {

    private Pem() {}

    public static RSAPrivateKey privateKey(String variable, String fileName) {
        try {
            return (RSAPrivateKey) KeyFactory.getInstance(
                "RSA"
            ).generatePrivate(
                new PKCS8EncodedKeySpec(read(variable, fileName))
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(
                "Bad private key in " + variable,
                e
            );
        }
    }

    public static RSAPublicKey publicKey(String variable, String fileName) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(read(variable, fileName))
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Bad public key in " + variable, e);
        }
    }

    private static byte[] read(String variable, String fileName) {
        var env = System.getenv();
        Path file = env.containsKey(variable)
            ? Path.of(env.get(variable))
            : Path.of(
                  env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls"),
                  fileName
              );
        try {
            return Base64.getMimeDecoder().decode(
                Files.readString(file).replaceAll("-----[A-Z ]+-----", "")
            );
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + file, e);
        }
    }
}
