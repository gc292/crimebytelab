package pt.tecnico.sirs.common;

import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

/**
 * Readable trace of the security mechanisms, for demonstrations. Enabled by DEBUG=true.
 * Passwords are never printed, and secrets only through {@link #shorten}.
 */
public final class Debug {

    public static final boolean ON = "true".equals(System.getenv("DEBUG"));

    private Debug() {}

    public static void log(String who, String message) {
        if (ON) {
            System.out.println("[DEBUG " + who + "] " + message);
        }
    }

    /** Enough of a cookie or token to recognise it, not enough to use it. */
    public static String shorten(String secret) {
        if (secret == null || secret.isEmpty()) {
            return "(none)";
        }
        return secret.substring(0, Math.min(8, secret.length())) + "...";
    }

    public static String describe(Certificate certificate) {
        var x509 = (X509Certificate) certificate;
        return (
            "'" +
            x509.getSubjectX500Principal().getName() +
            "' issued by '" +
            x509.getIssuerX500Principal().getName() +
            "'"
        );
    }
}
