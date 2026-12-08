package pt.tecnico.sirs.authserver;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Pem;

/**
 * Signs access tokens (JWT, RS256) with the private key in JWT_PRIVATE_KEY.
 * TOKEN_TTL is their lifetime in seconds (600).
 */
final class TokenIssuer {

    final Duration lifetime = Duration.ofSeconds(
        Long.parseLong(System.getenv().getOrDefault("TOKEN_TTL", "600"))
    );
    private final RSAPrivateCrtKey privateKey =
        (RSAPrivateCrtKey) Pem.privateKey("JWT_PRIVATE_KEY", "jwt-private.pem");
    private final Algorithm algorithm = Algorithm.RSA256(null, privateKey);

    /** The tokens this server issued still being valid: the public key is the private key's own. */
    private final com.auth0.jwt.JWTVerifier verifier =
        com.auth0.jwt.JWT.require(Algorithm.RSA256(publicKey(privateKey), null))
            .withIssuer("auth-server")
            .withAudience("case-manager")
            .withClaimPresence("sub")
            .withClaimPresence("role")
            .withClaimPresence("exp")
            .build();

    private static RSAPublicKey publicKey(RSAPrivateCrtKey key) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent())
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The claims of a valid "Bearer ..." header; empty if it is missing, forged or expired. */
    Optional<DecodedJWT> verify(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                verifier.verify(header.substring("Bearer ".length()))
            );
        } catch (JWTVerificationException e) {
            return Optional.empty();
        }
    }

    /** @param amr how the user proved who they are: pwd (password), cert (a signature with their certificate) */
    String issue(String userId, String role, String... amr) {
        Instant now = Instant.now();
        String id = UUID.randomUUID().toString();
        Debug.log(
            "auth-server",
            "token SIGNED: sub=" +
                userId +
                " role=" +
                role +
                " jti=" +
                id +
                " valid for " +
                lifetime.toSeconds() +
                " s"
        );
        return JWT.create()
            .withIssuer("auth-server")
            .withAudience("case-manager")
            .withSubject(userId)
            .withClaim("role", role)
            .withArrayClaim("amr", amr)
            .withJWTId(id)
            .withIssuedAt(now)
            .withExpiresAt(now.plus(lifetime))
            .sign(algorithm);
    }
}
