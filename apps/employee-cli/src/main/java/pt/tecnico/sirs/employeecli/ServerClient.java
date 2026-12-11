package pt.tecnico.sirs.employeecli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/**
 * HTTPS client with mutual authentication.
 * Settings come from the environment:
 * SERVER_URL (https://ui.crimebytelab.test), TLS_DIR (~/tls, with keystore.p12 and truststore.p12),
 * KEYSTORE_PASSWORD (asked for if not set; the same for both stores).
 */
final class ServerClient {

    private static final boolean DEBUG = "true".equals(System.getenv("DEBUG"));

    private final HttpClient http;
    private final URI server;
    private final TrustManagerFactory trust;
    private final KeyManagerFactory keys;

    private ServerClient(
        HttpClient http,
        URI server,
        TrustManagerFactory trust,
        KeyManagerFactory keys
    ) {
        this.trust = trust;
        this.keys = keys;
        this.http = http;
        this.server = server;
    }

    static ServerClient fromEnvironment()
        throws IOException, GeneralSecurityException
    {
        var env = System.getenv();
        Path dir = Path.of(
            env.getOrDefault(
                "TLS_DIR",
                System.getProperty("user.home") + "/tls"
            )
        );
        char[] password = password(env.get("KEYSTORE_PASSWORD"));

        var keyStore = load(dir.resolve("keystore.p12"), password);
        if (DEBUG) {
            var own = (X509Certificate) keyStore.getCertificate(
                keyStore.aliases().nextElement()
            );
            trace(
                "my certificate, offered to the server: " +
                    own.getSubjectX500Principal().getName()
            );
        }
        var keys = KeyManagerFactory.getInstance(
            KeyManagerFactory.getDefaultAlgorithm()
        );
        keys.init(keyStore, password);
        var trust = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        );
        trust.init(load(dir.resolve("truststore.p12"), password));

        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);

        var http = HttpClient.newBuilder()
            .sslContext(context)
            .cookieHandler(new CookieManager()) // keeps the session cookie, in memory only
            .connectTimeout(Duration.ofSeconds(5))
            .build();
        return new ServerClient(
            http,
            URI.create(
                env.getOrDefault("SERVER_URL", "https://ui.crimebytelab.test")
            ),
            trust,
            keys
        );
    }

    HttpResponse<String> get(String path)
        throws IOException, InterruptedException
    {
        var request = HttpRequest.newBuilder(server.resolve(path)).timeout(
            Duration.ofSeconds(10)
        );
        return send(request.build());
    }

    HttpResponse<String> postJson(String path, String json)
        throws IOException, InterruptedException
    {
        return post(
            path,
            HttpRequest.BodyPublishers.ofString(json),
            "application/json",
            Duration.ofSeconds(10)
        );
    }

    /** The file name as the server will see it; also what the signed statement names. */
    static String partName(Path file) {
        return file.getFileName().toString().replaceAll("[\"\r\n]", "_");
    }

    /** multipart/form-data: the text fields, then the file (streamed) in the part "file". */
    HttpResponse<String> postFile(
        String path,
        Map<String, String> fields,
        Path file
    ) throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        var head = new StringBuilder();
        fields.forEach((name, value) ->
            head
                .append("--")
                .append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"")
                .append(name)
                .append("\"\r\n\r\n")
                .append(value)
                .append("\r\n")
        );
        // quotes and line breaks would break out of the part header
        String filename = partName(file);
        head.append("--")
            .append(boundary)
            .append(
                "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
            )
            .append(filename)
            .append("\"\r\nContent-Type: application/octet-stream\r\n\r\n");
        var body = HttpRequest.BodyPublishers.concat(
            HttpRequest.BodyPublishers.ofString(head.toString()),
            HttpRequest.BodyPublishers.ofFile(file),
            HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")
        );
        // a large file needs time to go up and to be encrypted and stored
        return post(
            path,
            body,
            "multipart/form-data; boundary=" + boundary,
            Duration.ofMinutes(5)
        );
    }

    private HttpResponse<String> post(
        String path,
        HttpRequest.BodyPublisher body,
        String contentType,
        Duration timeout
    ) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(server.resolve(path))
            .timeout(timeout)
            .header("Content-Type", contentType)
            .POST(body);
        return send(request.build());
    }

    /**
     * Connects to the server twice, once with this machine's client certificate and once without, and shows what
     * each side proved. The server must serve the first and refuse the second.
     */
    void tryWithoutCertificate() throws GeneralSecurityException {
        var with = SSLContext.getInstance("TLS");
        with.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        var without = SSLContext.getInstance("TLS");
        without.init(null, trust.getTrustManagers(), null);

        boolean served = probe("1. With this machine's certificate", with);
        boolean refused = !probe("2. Without a certificate", without);
        System.out.println(
            served && refused
                ? "RESULT: ok, the server answers only a client that proves who it is."
                : "RESULT: PROBLEM, " +
                    (served ? "" : "the client with a certificate was not served. ") +
                    (refused ? "" : "the client without a certificate WAS served.")
        );
    }

    /** One TLS connection and one request. True if the server answered it. */
    private boolean probe(String label, SSLContext context) {
        System.out.println(label);
        int port = server.getPort() == -1 ? 443 : server.getPort();
        try (
            var socket = (SSLSocket) context
                .getSocketFactory()
                .createSocket(server.getHost(), port)
        ) {
            socket.setSoTimeout(10_000);
            var parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS"); // the name must match the certificate
            socket.setSSLParameters(parameters);
            socket.startHandshake();
            var session = socket.getSession();
            var peer = (X509Certificate) session.getPeerCertificates()[0];
            var local = session.getLocalCertificates();
            System.out.println("   " + session.getProtocol() + ", " + session.getCipherSuite());
            System.out.println("   the server proved it is: " + peer.getSubjectX500Principal().getName());
            System.out.println("     (issued by " + peer.getIssuerX500Principal().getName() + ")");
            System.out.println(
                "   we presented: " +
                    (local == null
                        ? "no certificate"
                        : ((X509Certificate) local[0]).getSubjectX500Principal().getName())
            );
            // A refused client certificate is only reported when the answer is read (TLS 1.3), so ask something.
            socket.getOutputStream().write(
                ("GET /health HTTP/1.1\r\nHost: " + server.getHost() + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII)
            );
            socket.getOutputStream().flush();
            String line = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
            ).readLine();
            if (line == null) {
                System.out.println("   REFUSED: the server closed the connection without answering");
                return false;
            }
            System.out.println("   the server answered: " + line);
            return true;
        } catch (IOException e) {
            System.out.println("   REFUSED by the server: " + e.getMessage());
            return false;
        }
    }

    /** Like {@link #postJson}, but the answer is kept as bytes: for a file. */
    HttpResponse<byte[]> postJsonForBytes(String path, String json)
        throws IOException, InterruptedException
    {
        var request = HttpRequest.newBuilder(server.resolve(path))
            .timeout(Duration.ofMinutes(5))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
        return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> send(HttpRequest request)
        throws IOException, InterruptedException
    {
        // read before sending: the answer may replace the cookie
        String cookie = DEBUG ? storedCookie() : null;
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (DEBUG) {
            var certificate = (X509Certificate) response
                .sslSession()
                .orElseThrow()
                .getPeerCertificates()[0];
            trace(request.method() + " " + request.uri().getPath());
            trace(
                "server certificate verified: " +
                    certificate.getSubjectX500Principal().getName()
            );
            trace("cookie sent: " + cookie);
            response
                .headers()
                .firstValue("Set-Cookie")
                .ifPresent(value ->
                    trace("cookie received: " + shorten(value))
                );
        }
        return response;
    }

    private String storedCookie() {
        var cookies = ((CookieManager) http.cookieHandler().orElseThrow())
            .getCookieStore()
            .getCookies();
        return cookies.isEmpty()
            ? "(none)"
            : shorten(cookies.get(0).toString());
    }

    /** Cuts the cookie value, keeping its name and attributes. */
    private static String shorten(String cookie) {
        return cookie.replaceAll("(=[^;]{8})[^;]+", "$1...");
    }

    private static void trace(String message) {
        System.out.println("[DEBUG employee-cli] " + message);
    }

    private static char[] password(String fromEnvironment) throws IOException {
        if (fromEnvironment != null) {
            return fromEnvironment.toCharArray();
        }
        var console = System.console();
        char[] typed =
            console == null
                ? null
                : console.readPassword("Keystore password: ");
        if (typed == null) {
            throw new IOException("Set KEYSTORE_PASSWORD or run in a terminal");
        }
        return typed;
    }

    private static KeyStore load(Path file, char[] password)
        throws IOException, GeneralSecurityException
    {
        var store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, password);
        }
        return store;
    }
}
