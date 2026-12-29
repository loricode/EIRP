package com.eirp.testing;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Publica una clave de firma y emite tokens como lo haría Keycloak, sin su tiempo de arranque. */
public final class TestIdentityServer {

    public static final String ISSUER = "http://identity.test/realms/eirp";
    public static final String AUDIENCE = "eirp-api";

    private final RSAKey key = newKey();
    private final HttpServer server;

    public TestIdentityServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        byte[] keys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/certs", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, keys.length);
            exchange.getResponseBody().write(keys);
            exchange.close();
        });
        server.start();
    }

    public void register(DynamicPropertyRegistry registry) {
        registry.add("eirp.security.issuer", () -> ISSUER);
        registry.add("eirp.security.jwks-uri", () -> "http://127.0.0.1:" + server.getAddress().getPort() + "/certs");
    }

    public String bearer(String client, String... permissions) {
        return "Bearer " + sign(key, ISSUER, AUDIENCE, Duration.ofMinutes(5), client, permissions);
    }

    /** Tokens que todo servicio debe rechazar. */
    public List<String> invalidBearers(String client, String... permissions) {
        return List.of(
                "Bearer " + sign(key, ISSUER, AUDIENCE, Duration.ofMinutes(-5), client, permissions),
                "Bearer " + sign(key, ISSUER, "other-api", Duration.ofMinutes(5), client, permissions),
                "Bearer " + sign(key, "http://other/realms/eirp", AUDIENCE, Duration.ofMinutes(5), client, permissions),
                "Bearer " + sign(newKey(), ISSUER, AUDIENCE, Duration.ofMinutes(5), client, permissions),
                "Bearer not-a-token");
    }

    private static String sign(
            RSAKey key, String issuer, String audience, Duration validity, String client, String... permissions) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject("id-of-" + client)
                .claim("azp", client)
                .claim("preferred_username", client)
                .claim("permissions", List.of(permissions))
                .issueTime(Date.from(now.minus(Duration.ofMinutes(10))))
                .expirationTime(Date.from(now.plus(validity)))
                .build();
        SignedJWT token = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        try {
            token.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return token.serialize();
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
