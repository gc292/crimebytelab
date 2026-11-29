package pt.tecnico.sirs.common;

import io.javalin.config.JavalinConfig;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import java.nio.file.Path;

/**
 * The only listener of an application: TLS with mutual authentication, on loopback.
 * nginx is the sole client, with a certificate of the Infra CA.
 * Settings come from the environment (set by the systemd unit):
 * BIND (127.0.0.1), PORT (8443), TLS_DIR (keystore.p12 and truststore.p12), KEYSTORE_PASSWORD.
 */
public final class Tls {

    private Tls() {
    }

    public static void listen(JavalinConfig config) {
        var env = System.getenv();
        Path dir = Path.of(env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls"));
        String password = env.get("KEYSTORE_PASSWORD");
        if (password == null) {
            throw new IllegalStateException("KEYSTORE_PASSWORD is not set");
        }

        config.jetty.modifyServer(server -> {
            var ssl = new SslContextFactory.Server();
            ssl.setKeyStoreType("PKCS12");
            ssl.setKeyStorePath(dir.resolve("keystore.p12").toString());
            ssl.setKeyStorePassword(password);
            ssl.setTrustStoreType("PKCS12");
            ssl.setTrustStorePath(dir.resolve("truststore.p12").toString());
            ssl.setTrustStorePassword(password);
            ssl.setNeedClientAuth(true);
            ssl.setIncludeProtocols("TLSv1.3", "TLSv1.2");

            var connector = new ServerConnector(server, ssl);
            connector.setHost(env.getOrDefault("BIND", "127.0.0.1"));
            connector.setPort(Integer.parseInt(env.getOrDefault("PORT", "8443")));
            server.addConnector(connector);
        });
    }
}
