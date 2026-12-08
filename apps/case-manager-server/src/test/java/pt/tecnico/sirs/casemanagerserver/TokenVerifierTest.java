package pt.tecnico.sirs.casemanagerserver;

import static org.junit.jupiter.api.Assertions.*;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TokenVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-08T22:00:00Z");
    private static KeyPair issuer, outsider;
    private static TokenVerifier verifier;

    @BeforeAll
    static void setUp() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        issuer = generator.generateKeyPair();
        outsider = generator.generateKeyPair();
        verifier = new TokenVerifier(
            (RSAPublicKey) issuer.getPublic(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private static String token(
        KeyPair key,
        Instant issuedAt,
        Instant expiresAt,
        Instant notBefore,
        String issuerName,
        String audience
    ) {
        var builder = JWT.create()
            .withIssuer(issuerName)
            .withAudience(audience)
            .withSubject("22222222-2222-4222-8222-222222222222")
            .withClaim("role", "manager")
            .withIssuedAt(issuedAt)
            .withExpiresAt(expiresAt);
        if (notBefore != null) builder.withNotBefore(notBefore);
        return (
            "Bearer " +
            builder.sign(
                Algorithm.RSA256(null, (RSAPrivateKey) key.getPrivate())
            )
        );
    }

    private static String token(Instant issuedAt, Instant expiresAt) {
        return token(
            issuer,
            issuedAt,
            expiresAt,
            null,
            "auth-server",
            "case-manager"
        );
    }

    @Test
    void acceptsFreshTokensWithAtMostTwoSecondsOfIssuerClockSkew() {
        for (int seconds = 0; seconds <= 2; seconds++) {
            assertTrue(
                verifier
                    .verify(
                        token(NOW.plusSeconds(seconds), NOW.plusSeconds(600))
                    )
                    .isPresent(),
                "issuer clock ahead by " + seconds
            );
        }
    }

    @Test
    void rejectsLargerFutureIssuedAt() {
        assertTrue(
            verifier
                .verify(token(NOW.plusSeconds(3), NOW.plusSeconds(600)))
                .isEmpty()
        );
    }

    @Test
    void doesNotExtendExpiration() {
        assertTrue(
            verifier.verify(token(NOW.minusSeconds(600), NOW)).isEmpty()
        );
        assertTrue(
            verifier
                .verify(token(NOW.minusSeconds(600), NOW.minusSeconds(1)))
                .isEmpty()
        );
        assertTrue(verifier.verify(token(NOW, NOW.plusSeconds(1))).isPresent());
    }

    @Test
    void doesNotAcceptFutureNotBefore() {
        assertTrue(
            verifier
                .verify(
                    token(
                        issuer,
                        NOW,
                        NOW.plusSeconds(600),
                        NOW.plusSeconds(1),
                        "auth-server",
                        "case-manager"
                    )
                )
                .isEmpty()
        );
    }

    @Test
    void stillChecksSignatureIssuerAndAudience() {
        assertTrue(
            verifier
                .verify(
                    token(
                        outsider,
                        NOW,
                        NOW.plusSeconds(600),
                        null,
                        "auth-server",
                        "case-manager"
                    )
                )
                .isEmpty()
        );
        assertTrue(
            verifier
                .verify(
                    token(
                        issuer,
                        NOW,
                        NOW.plusSeconds(600),
                        null,
                        "other-server",
                        "case-manager"
                    )
                )
                .isEmpty()
        );
        assertTrue(
            verifier
                .verify(
                    token(
                        issuer,
                        NOW,
                        NOW.plusSeconds(600),
                        null,
                        "auth-server",
                        "other-service"
                    )
                )
                .isEmpty()
        );
    }

    @Test
    void rejectsMissingClaimsAndMalformedHeaders() {
        var algorithm = Algorithm.RSA256(
            null,
            (RSAPrivateKey) issuer.getPrivate()
        );
        assertTrue(verifier.verify(null).isEmpty());
        assertTrue(verifier.verify("Basic credentials").isEmpty());
        assertTrue(verifier.verify("Bearer not-a-token").isEmpty());
        assertTrue(
            verifier
                .verify(
                    "Bearer " +
                        JWT.create()
                            .withIssuer("auth-server")
                            .withAudience("case-manager")
                            .withSubject("user")
                            .withClaim("role", "manager")
                            .sign(algorithm)
                )
                .isEmpty()
        );
        assertTrue(
            verifier
                .verify(
                    "Bearer " +
                        JWT.create()
                            .withIssuer("auth-server")
                            .withAudience("case-manager")
                            .withExpiresAt(NOW.plusSeconds(600))
                            .sign(algorithm)
                )
                .isEmpty()
        );
    }
}
