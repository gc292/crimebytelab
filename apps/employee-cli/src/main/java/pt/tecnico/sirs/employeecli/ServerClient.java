package pt.tecnico.sirs.employeecli;

import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * HTTPS client with mutual authentication.
 * Settings come from the environment:
 * SERVER_URL (https://ui.crimebytelab.test), TLS_DIR (~/tls, with keystore.p12 and truststore.p12),
 * KEYSTORE_PASSWORD (asked for if not set; the same for both stores).
 */
final class ServerClient {

    private final HttpClient http;
    private final URI server;

    private ServerClient(HttpClient http, URI server) {
        this.http = http;
        this.server = server;
    }

    static ServerClient fromEnvironment() throws IOException, GeneralSecurityException {
        var env = System.getenv();
        Path dir = Path.of(env.getOrDefault("TLS_DIR", System.getProperty("user.home") + "/tls"));
        char[] password = password(env.get("KEYSTORE_PASSWORD"));

        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(load(dir.resolve("keystore.p12"), password), password);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(load(dir.resolve("truststore.p12"), password));

        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);

        var http = HttpClient.newBuilder()
                .sslContext(context)
                .cookieHandler(new CookieManager()) // keeps the session cookie, in memory only
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        return new ServerClient(http,
                URI.create(env.getOrDefault("SERVER_URL", "https://ui.crimebytelab.test")));
    }

    HttpResponse<String> get(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(server.resolve(path)).timeout(Duration.ofSeconds(10));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> postJson(String path, String json) throws IOException, InterruptedException {
        return post(path, HttpRequest.BodyPublishers.ofString(json), "application/json");
    }

    /** multipart/form-data: the text fields, then the file (streamed) in the part "file". */
    HttpResponse<String> postFile(String path, Map<String, String> fields, Path file)
            throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        var head = new StringBuilder();
        fields.forEach((name, value) -> head.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"").append(name)
                .append("\"\r\n\r\n").append(value).append("\r\n"));
        // quotes and line breaks would break out of the part header
        String filename = file.getFileName().toString().replaceAll("[\"\r\n]", "_");
        head.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"").append(filename)
                .append("\"\r\nContent-Type: application/octet-stream\r\n\r\n");
        var body = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(head.toString()),
                HttpRequest.BodyPublishers.ofFile(file),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        return post(path, body, "multipart/form-data; boundary=" + boundary);
    }

    private HttpResponse<String> post(String path, HttpRequest.BodyPublisher body, String contentType)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(server.resolve(path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", contentType)
                .POST(body);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static char[] password(String fromEnvironment) throws IOException {
        if (fromEnvironment != null) {
            return fromEnvironment.toCharArray();
        }
        var console = System.console();
        char[] typed = console == null ? null : console.readPassword("Keystore password: ");
        if (typed == null) {
            throw new IOException("Set KEYSTORE_PASSWORD or run in a terminal");
        }
        return typed;
    }

    private static KeyStore load(Path file, char[] password) throws IOException, GeneralSecurityException {
        var store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, password);
        }
        return store;
    }
}
