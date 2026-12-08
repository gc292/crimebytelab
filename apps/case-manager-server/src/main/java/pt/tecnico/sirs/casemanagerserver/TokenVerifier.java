package pt.tecnico.sirs.casemanagerserver;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.Optional;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Pem;

/** Checks access tokens locally, with the Auth server's public key (JWT_PUBLIC_KEY). */
final class TokenVerifier {

    private final JWTVerifier verifier;

    TokenVerifier() {
        this(
            Pem.publicKey("JWT_PUBLIC_KEY", "jwt-public.pem"),
            Clock.systemUTC()
        );
    }

    TokenVerifier(RSAPublicKey publicKey, Clock clock) {
        // Only RS256 is accepted, whatever algorithm the token claims.
        var verification = JWT.require(Algorithm.RSA256(publicKey, null))
            .withIssuer("auth-server")
            .withAudience("case-manager")
            // Tolerate small issuer clock drift without extending exp or relaxing nbf.
            .acceptIssuedAt(2)
            .withClaimPresence("sub")
            .withClaimPresence("role")
            .withClaimPresence("exp");
        verifier = ((JWTVerifier.BaseVerification) verification).build(clock);
    }

    /** The claims of a valid "Bearer ..." header; empty if it is missing, forged or expired. */
    Optional<DecodedJWT> verify(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            Debug.log("case-manager-server", "token REJECTED: none received");
            return Optional.empty();
        }
        try {
            var token = verifier.verify(header.substring("Bearer ".length()));
            Debug.log(
                "case-manager-server",
                "token signature VERIFIED: sub=" +
                    token.getSubject() +
                    " role=" +
                    token.getClaim("role").asString() +
                    " jti=" +
                    token.getId() +
                    " expires " +
                    token.getExpiresAtAsInstant()
            );
            return Optional.of(token);
        } catch (JWTVerificationException e) {
            Debug.log(
                "case-manager-server",
                "token REJECTED: " + e.getMessage()
            );
            return Optional.empty();
        }
    }
}
