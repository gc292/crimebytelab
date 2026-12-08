package pt.tecnico.sirs.casemanagerserver;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.util.Optional;
import pt.tecnico.sirs.common.Debug;
import pt.tecnico.sirs.common.Pem;

/** Checks access tokens locally, with the Auth server's public key (JWT_PUBLIC_KEY). */
final class TokenVerifier {

    // only RS256 is accepted, whatever algorithm the token claims
    private final JWTVerifier verifier = JWT.require(
        Algorithm.RSA256(
            Pem.publicKey("JWT_PUBLIC_KEY", "jwt-public.pem"),
            null
        )
    )
        .withIssuer("auth-server")
        .withAudience("case-manager")
        .withClaimPresence("sub")
        .withClaimPresence("role")
        .withClaimPresence("exp")
        .build();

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
