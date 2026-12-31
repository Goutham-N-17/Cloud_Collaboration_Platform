package com.collab.security;

import com.collab.common.GlobalExceptionHandler.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;

/**
 * Everything needs a valid access token unless listed here.
 *
 * <p>Spring's CSRF tokens are off because requests are authorized by a bearer header, which a
 * foreign site cannot make the browser send. The two endpoints that use the refresh cookie have
 * their own protection: SameSite=Strict plus the custom header checked in AuthController.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, TokenService tokens, ObjectMapper json) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/auth/password/**").permitAll()
                        // Each of these checks its own credential: a share link, a ticket or the internal token.
                        .requestMatchers("/api/v1/shared/**", "/api/v1/downloads/**", "/ws", "/internal/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/actuator/**", "/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.decoder(tokens.decoder(TokenService.ACCESS)))
                        .authenticationEntryPoint((req, res, e) -> write(res, json, 401, "UNAUTHENTICATED", "Sign in to continue")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, x) -> write(res, json, 401, "UNAUTHENTICATED", "Sign in to continue"))
                        .accessDeniedHandler((req, res, x) -> write(res, json, 403, "FORBIDDEN", "You may not do this")))
                .build();
    }

    private static void write(HttpServletResponse response, ObjectMapper json, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ApiError.of(code, message));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}
