package com.collab.security;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Issues and checks signed, short-lived tokens. The audience separates their purposes, so a
 * download ticket can never be used as a login and the other way round.
 */
@Component
public class TokenService {
    public static final String ACCESS = "access";
    public static final String DOWNLOAD = "download";
    public static final String LINK = "link";

    private final SecretKey key;
    private final NimbusJwtEncoder encoder;

    public TokenService(CollabProperties properties) {
        key = new SecretKeySpec(properties.security().signingSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    public String issue(String audience, String subject, Duration ttl, Map<String, Object> claims) {
        Instant now = Instant.now();
        JwtClaimsSet set = JwtClaimsSet.builder().subject(subject).audience(java.util.List.of(audience))
                .issuedAt(now).expiresAt(now.plus(ttl)).claims(c -> c.putAll(claims)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), set)).getTokenValue();
    }

    public JwtDecoder decoder(String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(Duration.ofSeconds(5)),
                jwt -> jwt.getAudience() != null && jwt.getAudience().contains(audience)
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Wrong audience", null))));
        return decoder;
    }

    public Jwt verify(String audience, String token) {
        try {
            return decoder(audience).decode(token);
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthenticated("INVALID_TICKET", "This link has expired. Request a new one.");
        }
    }
}
