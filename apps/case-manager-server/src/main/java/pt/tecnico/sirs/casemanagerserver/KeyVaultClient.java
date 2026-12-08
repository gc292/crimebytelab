package pt.tecnico.sirs.casemanagerserver;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import pt.tecnico.sirs.common.Tls;

/** Wraps and unwraps the case keys in the Key Vault, over mutual TLS. KEY_VAULT_URL sets its address. */
final class KeyVaultClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final String baseUrl;

    private KeyVaultClient(HttpClient http, String baseUrl) {
        this.http = http;
        this.baseUrl = baseUrl;
    }

    static KeyVaultClient fromEnvironment() {
        return new KeyVaultClient(
            HttpClient.newBuilder()
                .sslContext(Tls.clientContext())
                .connectTimeout(Duration.ofSeconds(5))
                .build(),
            System.getenv().getOrDefault(
                "KEY_VAULT_URL",
                "https://10.10.50.32:443"
            )
        );
    }

    byte[] wrap(byte[] key) throws IOException, InterruptedException {
        return call("/wrap", "dek", key, "wrappedDek");
    }

    byte[] unwrap(byte[] wrappedKey) throws IOException, InterruptedException {
        return call("/unwrap", "wrappedDek", wrappedKey, "dek");
    }

    private byte[] call(
        String path,
        String field,
        byte[] value,
        String answerField
    ) throws IOException, InterruptedException {
        var body = JSON.writeValueAsString(
            Map.of(field, Base64.getEncoder().encodeToString(value))
        );
        var request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(
                "Key Vault answered " + response.statusCode() + " to " + path
            );
        }
        return Base64.getDecoder().decode(
            JSON.readTree(response.body()).path(answerField).asText()
        );
    }
}
