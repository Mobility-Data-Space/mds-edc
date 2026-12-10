package eu.dataspace.connector.tests.extensions;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.json.Json;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.util.stream.Collectors.toMap;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * Minimal OAuth2 authorization server for the Data Plane Signaling {@code oauth2_client_credentials} profile: it
 * issues, through the client credentials grant, JWTs whose subject is the client id and whose audience is the one
 * registered for the client, and exposes the JWKS to verify them.
 */
public class SignalingAuthorizationServerExtension implements BeforeAllCallback, AfterAllCallback {

    private final int port = getFreePort();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final RSAKey key;
    private HttpServer server;

    public SignalingAuthorizationServerExtension() {
        try {
            key = new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void beforeAll(ExtensionContext context) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/token", this::token);
        server.createContext("/jwks", exchange -> respond(exchange, 200, new JWKSet(key.toPublicJWK()).toString()));
        server.start();
    }

    @Override
    public void afterAll(ExtensionContext context) {
        server.stop(0);
    }

    /**
     * Register a client, returning its secret: the tokens issued to it carry the audience, as the recipient of its
     * requests expects.
     */
    public String registerClient(String clientId, String audience) {
        return clients.computeIfAbsent(clientId, k -> new Client(UUID.randomUUID().toString(), audience)).secret();
    }

    public String tokenUrl() {
        return "http://localhost:%d/token".formatted(port);
    }

    public String jwksUrl() {
        return "http://localhost:%d/jwks".formatted(port);
    }

    private void token(HttpExchange exchange) throws IOException {
        var form = Arrays.stream(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("&"))
                .map(it -> it.split("=", 2))
                .filter(it -> it.length == 2)
                .collect(toMap(it -> URLDecoder.decode(it[0], StandardCharsets.UTF_8), it -> URLDecoder.decode(it[1], StandardCharsets.UTF_8), (a, b) -> a));

        var clientId = form.get("client_id");
        var client = clientId == null ? null : clients.get(clientId);
        if (!"client_credentials".equals(form.get("grant_type")) || client == null || !client.secret().equals(form.get("client_secret"))) {
            respond(exchange, 401, Json.createObjectBuilder().add("error", "invalid_client").build().toString());
            return;
        }

        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .issuer(tokenUrl())
                .subject(clientId)
                .audience(client.audience())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(key));
            var body = Json.createObjectBuilder()
                    .add("access_token", jwt.serialize())
                    .add("token_type", "Bearer")
                    .add("expires_in", 300)
                    .build().toString();
            respond(exchange, 200, body);
        } catch (JOSEException e) {
            respond(exchange, 500, e.getMessage());
        }
    }

    private record Client(String secret, String audience) {
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
