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
        return send("GET", path, HttpRequest.BodyPublishers.noBody(), null);
    }

    HttpResponse<String> delete(String path) throws IOException, InterruptedException {
        return send("DELETE", path, HttpRequest.BodyPublishers.noBody(), null);
    }

    HttpResponse<String> postJson(String path, String json) throws IOException, InterruptedException {
        return send("POST", path, HttpRequest.BodyPublishers.ofString(json), "application/json");
    }

    HttpResponse<String> postFile(String path, Path file) throws IOException, InterruptedException {
        return send("POST", path, HttpRequest.BodyPublishers.ofFile(file), "application/octet-stream");
    }

    private HttpResponse<String> send(String method, String path, HttpRequest.BodyPublisher body,
                                      String contentType) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(server.resolve(path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body);
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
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
