package com.eirp.operations.adapter.web;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.DispatcherType;
import java.net.MalformedURLException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/** Valida los tokens localmente. Lo que no está permitido de forma explícita se rechaza. */
@Configuration
class SecurityConfiguration {

    /** Tiempo que se conservan las claves de firma si el servidor de identidad no responde. */
    private static final Duration OUTAGE_TOLERANCE = Duration.ofHours(1);
    private static final String ALERTS_USER = "grafana";

    /**
     * Las alertas llegan con una contraseña propia y no con un token: también deben llegar si el servidor de
     * identidad está caído. Solo sirve para esta ruta.
     */
    @Bean
    @Order(1)
    SecurityFilterChain alerts(HttpSecurity http, @Value("${eirp.incidents.alerts-password}") String password)
            throws Exception {
        if (password.isBlank()) {
            LoggerFactory.getLogger(SecurityConfiguration.class)
                    .warn("No password for incoming alerts: all of them will be rejected");
        }
        AuthenticationManager grafana = request -> {
            byte[] received = String.valueOf(request.getCredentials()).getBytes(StandardCharsets.UTF_8);
            if (password.isBlank()
                    || !ALERTS_USER.equals(request.getName())
                    || !MessageDigest.isEqual(received, password.getBytes(StandardCharsets.UTF_8))) {
                throw new BadCredentialsException("Invalid alert credentials");
            }
            return UsernamePasswordAuthenticationToken.authenticated(ALERTS_USER, null, List.of());
        };
        return http.securityMatcher("/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, "/internal/alerts").authenticated()
                        .anyRequest().denyAll())
                .authenticationManager(grafana)
                .httpBasic(Customizer.withDefaults())
                .build();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").hasAuthority("metrics:read")
                        .requestMatchers(HttpMethod.GET, "/api/v1/failures", "/api/v1/failures/*")
                                .hasAnyAuthority("failures:read", "failures:operate")
                        .requestMatchers(HttpMethod.POST, "/api/v1/failures/replays", "/api/v1/failures/*/discard")
                                .hasAuthority("failures:operate")
                        .requestMatchers(HttpMethod.GET, "/api/v1/incidents", "/api/v1/incidents/*")
                                .hasAnyAuthority("incidents:read", "incidents:operate")
                        .requestMatchers(
                                HttpMethod.POST, "/api/v1/incidents/*/acknowledge", "/api/v1/incidents/*/close")
                                .hasAuthority("incidents:operate")
                        .requestMatchers(HttpMethod.GET, "/api/v1/catalog/**").hasAuthority("catalog:read")
                        .requestMatchers(HttpMethod.GET, "/api/v1/audit").hasAuthority("audit:read")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    JwtAuthenticationConverter permissions() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("permissions");
        authorities.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    JwtDecoder jwtDecoder(
            @Value("${eirp.security.issuer}") String issuer,
            @Value("${eirp.security.jwks-uri}") URI jwksUri,
            @Value("${eirp.security.audience}") String audience)
            throws MalformedURLException {
        JWKSource<SecurityContext> keys = JWKSourceBuilder.create(jwksUri.toURL())
                .retrying(true)
                .outageTolerant(OUTAGE_TOLERANCE.toMillis())
                .build();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(keys).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<List<String>>(
                        JwtClaimNames.AUD, audiences -> audiences != null && audiences.contains(audience))));
        return decoder;
    }
}
