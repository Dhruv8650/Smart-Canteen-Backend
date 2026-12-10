package com.smartcanteen.backend.service;

import com.smartcanteen.backend.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.Key;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    private static final String SECRET =
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final long ACCESS_EXPIRATION = 900_000L;
    private static final long REFRESH_EXPIRATION = 43_200_000L;

    private JwtProperties properties;
    private JwtService service;

    @BeforeEach
    void setUp() {
        properties = new JwtProperties();
        properties.setSecret(SECRET);
        properties.setAccessTokenExpiration(ACCESS_EXPIRATION);
        properties.setRefreshTokenExpiration(REFRESH_EXPIRATION);
        service = new JwtService(properties);
    }

    @Test
    void generatedTokensUseCentralizedConfiguredExpirations() {
        Claims accessClaims = claims(service.generateToken("user@example.test"));
        Claims refreshClaims = claims(
                service.generateRefreshToken("user@example.test")
        );

        assertEquals(
                ACCESS_EXPIRATION,
                accessClaims.getExpiration().getTime()
                        - accessClaims.getIssuedAt().getTime(),
                2L
        );
        assertEquals(
                REFRESH_EXPIRATION,
                refreshClaims.getExpiration().getTime()
                        - refreshClaims.getIssuedAt().getTime(),
                2L
        );
    }

    @Test
    void jwtPropertiesRejectMissingAndNonPositiveValues() {
        JwtProperties invalid = new JwtProperties();
        Validator validator = Validation
                .buildDefaultValidatorFactory()
                .getValidator();

        assertFalse(validator.validate(invalid).isEmpty());

        invalid.setSecret(SECRET);
        invalid.setAccessTokenExpiration(0L);
        invalid.setRefreshTokenExpiration(-1L);

        assertTrue(validator.validate(invalid).size() >= 2);
    }

    private Claims claims(String token) {
        byte[] keyBytes = Decoders.BASE64.decode(SECRET);
        Key key = Keys.hmacShaKeyFor(keyBytes);
        return Jwts.parserBuilder()
                .setSigningKey(key)
                .build()
                .parseClaimsJws(token)
                .getBody();
    }
}
