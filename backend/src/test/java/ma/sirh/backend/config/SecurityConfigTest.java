package ma.sirh.backend.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import ma.sirh.backend.service.LoginRateLimiter;

class SecurityConfigTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef"; // 32 octets
    private static final byte[] KEY = SECRET.getBytes(StandardCharsets.UTF_8);

    private final SecurityConfig config = new SecurityConfig();


    @Test
    void jwtKeyGeneratesEphemeralKeyWhenNoSecretAndNoConseiller() {
        byte[] key = config.jwtKey("", "");
        assertEquals(32, key.length);
    }

    @Test
    void jwtKeyEphemeralKeyAcceptsBlankConseillerUsername() {
        byte[] key1 = config.jwtKey("", "   ");
        byte[] key2 = config.jwtKey("", "   ");
        assertEquals(32, key1.length);
        assertFalse(Arrays.equals(key1, key2), "Deux clés éphémères doivent différer");
    }

    @Test
    void jwtKeyRejectsMissingSecretWhenConseillerConfigured() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> config.jwtKey("", "conseiller"));
        assertEquals("JWT_SECRET requis avec un compte Conseiller", ex.getMessage());
    }

    @Test
    void jwtKeyRejectsTooShortSecret() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> config.jwtKey("0123456789abcdef0123456789abcde", "")); // 31 octets
        assertEquals("JWT_SECRET doit contenir au moins 32 octets UTF-8", ex.getMessage());
    }

    @Test

    void jwtKeyReturnsConfiguredSecretBytes() {
        assertArrayEquals(KEY, config.jwtKey(SECRET, ""));
        assertArrayEquals(KEY, config.jwtKey(SECRET, "conseiller"));
    }


    @Test
    void passwordEncoderIsBCrypt() {
        PasswordEncoder encoder = config.passwordEncoder();
        assertInstanceOf(BCryptPasswordEncoder.class, encoder);

        String hash = encoder.encode("secret");
        assertTrue(encoder.matches("secret", hash));
        assertFalse(encoder.matches("autre", hash));
    }

    @Test
    void loginRateLimiterIsCreated() {
        LoginRateLimiter limiter = config.loginRateLimiter(5, 300L, 10000);
        assertNotNull(limiter);
    }


    @Test
    void jwtEncoderProducesTokenDecodableByJwtDecoder() {
        JwtEncoder encoder = config.jwtEncoder(KEY);
        JwtDecoder decoder = config.jwtDecoder(KEY);

        String token = token(encoder, "sirh-backend", Instant.now().plusSeconds(3600));
        Jwt jwt = decoder.decode(token);


        assertEquals("sirh-backend", jwt.getClaimAsString("iss"));
        assertEquals("user", jwt.getSubject());
    }

    @Test
    void jwtDecoderRejectsExpiredToken() {
        JwtEncoder encoder = config.jwtEncoder(KEY);
        JwtDecoder decoder = config.jwtDecoder(KEY);

        String expired = token(encoder, "sirh-backend", Instant.now().minusSeconds(3600));
        assertThrows(JwtValidationException.class, () -> decoder.decode(expired));
    }

    @Test
    void jwtDecoderRejectsWrongIssuer() {
        JwtEncoder encoder = config.jwtEncoder(KEY);
        JwtDecoder decoder = config.jwtDecoder(KEY);

        String wrongIssuer = token(encoder, "autre-issuer", Instant.now().plusSeconds(3600));
        assertThrows(JwtValidationException.class, () -> decoder.decode(wrongIssuer));
    }

    private static String token(JwtEncoder encoder, String issuer, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject("user")
                .issuedAt(expiresAt.minusSeconds(60))
                .expiresAt(expiresAt)
                .claim("scope", "conseiller")
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();

        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}