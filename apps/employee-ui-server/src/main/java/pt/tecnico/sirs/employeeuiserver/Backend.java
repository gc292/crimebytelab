package pt.tecnico.sirs.employeeuiserver;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import pt.tecnico.sirs.common.Debug;

/** One internal server (Auth or Case Manager), reached over mutual TLS. */
final class Backend {

    private final HttpClient http;
    private final String baseUrl;

    Backend(SSLContext tls, String baseUrl) {
        this.http = HttpClient.newBuilder()
            .sslContext(tls)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
        this.baseUrl = baseUrl;
    }

    /**
     * Builds the request from scratch: no header sent by the client is passed on,
     * so it cannot supply its own Authorization or X-Client-Origin.
     */
    HttpResponse<byte[]> send(
        String method,
        String pathAndQuery,
        byte[] body,
        String contentType,
        String clientOrigin,
        String accessToken
    ) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + pathAndQuery))
            .timeout(Duration.ofSeconds(60)) // an evidence upload takes longer than a login
            .method(method, HttpRequest.BodyPublishers.ofByteArray(body))
            .header("X-Client-Origin", clientOrigin);
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (accessToken != null) {
            request.header("Authorization", "Bearer " + accessToken);
        }
        var response = http.send(
            request.build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        if (Debug.ON && response.sslSession().isPresent()) {
            Debug.log(
                "employee-ui-server",
                "forwarded to " +
                    baseUrl +
                    pathAndQuery +
                    " (access token " +
                    Debug.shorten(accessToken) +
                    ")"
            );
            Debug.log(
                "employee-ui-server",
                "its certificate verified: " +
                    Debug.describe(
                        response.sslSession().get().getPeerCertificates()[0]
                    )
            );
        }
        return response;
    }
}
