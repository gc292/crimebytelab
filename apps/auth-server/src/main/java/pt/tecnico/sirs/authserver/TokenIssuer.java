package pt.tecnico.sirs.authserver;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Pem;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Signs access tokens (JWT, RS256) with the private key in JWT_PRIVATE_KEY.
 * TOKEN_TTL is their lifetime in seconds (600).
 */
final class TokenIssuer {

    final Duration lifetime = Duration.ofSeconds(
            Long.parseLong(System.getenv().getOrDefault("TOKEN_TTL", "600")));
    private final Algorithm algorithm = Algorithm.RSA256(null, Pem.privateKey("JWT_PRIVATE_KEY", "jwt-private.pem"));

    String issue(String userId, String role) {
        Instant now = Instant.now();
        String id = UUID.randomUUID().toString();
        Debug.log("auth-server", "token SIGNED: sub=" + userId + " role=" + role + " jti=" + id
                + " valid for " + lifetime.toSeconds() + " s");
        return JWT.create()
                .withIssuer("auth-server")
                .withAudience("case-manager")
                .withSubject(userId)
                .withClaim("role", role)
                .withArrayClaim("amr", new String[] {"pwd"})
                .withJWTId(id)
                .withIssuedAt(now)
                .withExpiresAt(now.plus(lifetime))
                .sign(algorithm);
    }
}
