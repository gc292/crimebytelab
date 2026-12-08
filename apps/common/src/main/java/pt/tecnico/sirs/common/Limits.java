package pt.tecnico.sirs.common;

/**
 * Size limits shared by the servers that carry evidence (the UI server and the Case Manager).
 * MAX_UPLOAD_MB sets the largest evidence file, in megabytes; both servers must use the same value,
 * so the smaller of the two does not refuse what the other accepts. A server buffers a whole upload
 * in memory, so raise it only together with the memory of the machine.
 */
public final class Limits {

    public static final int DEFAULT_UPLOAD_MB = 32;
    /** A request carries the file plus form fields and boundaries. */
    private static final long OVERHEAD = 1024 * 1024;

    private Limits() {}

    /** The largest evidence file, in bytes. */
    public static long maxUploadBytes() {
        String value = System.getenv("MAX_UPLOAD_MB");
        long megabytes = DEFAULT_UPLOAD_MB;
        if (value != null) {
            try {
                megabytes = Long.parseLong(value.strip());
            } catch (NumberFormatException e) {
                throw new IllegalStateException(
                    "MAX_UPLOAD_MB must be a whole number, not " + value
                );
            }
            if (megabytes < 1 || megabytes > 1024) {
                throw new IllegalStateException(
                    "MAX_UPLOAD_MB must be between 1 and 1024"
                );
            }
        }
        return megabytes * 1024 * 1024;
    }

    /** The largest request: the file and its form fields. */
    public static long maxRequestBytes() {
        return maxUploadBytes() + OVERHEAD;
    }
}
