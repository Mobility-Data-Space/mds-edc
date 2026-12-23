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
import org.eclipse.edc.api.authentication.OauthTokenProvider;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.util.stream.Collectors.toMap;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * Minimal OAuth2 authorization server for the Data Plane Signaling authorization profiles, that exposes the JWKS to
 * verify the JWTs it issues:
 * <ul>
 *     <li>{@code oauth2_client_credentials}: through the client credentials grant, JWTs whose subject is the client id
 *     and whose audience is the one registered for the client</li>
 *     <li>{@code oauth2_token_exchange}: as <a href="https://github.com/eclipse-cfm/jwtlet">jwtlet</a> does, through the
 *     token exchange grant (RFC 8693), JWTs whose subject is the requested resource, if the workload credential
 *     presented as subject token is allowed to speak for it, with the requested audience and scope</li>
 * </ul>
 */
public class SignalingAuthorizationServerExtension implements BeforeAllCallback, AfterAllCallback {

    private final int port = getFreePort();
    private static final String TOKEN_EXCHANGE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange";

    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final Map<String, String> workloadCredentials = new ConcurrentHashMap<>();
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

    /**
     * Create a workload credential allowed to speak for the resource in the token exchange, returning the file it is
     * written to, as a projected Kubernetes ServiceAccount token is.
     */
    public Path workloadCredentialFile(String resource) {
        try {
            var credential = UUID.randomUUID().toString();
            workloadCredentials.put(credential, resource);
            var file = Files.createTempFile("workload-credential", ".token");
            file.toFile().deleteOnExit();
            return Files.writeString(file, credential);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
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

        var claims = claims();

        if (TOKEN_EXCHANGE_GRANT_TYPE.equals(form.get("grant_type"))) {
            var resource = form.get("resource");
            var subjectToken = form.get("subject_token");
            var scope = form.get("scope");
            if (resource == null || subjectToken == null || scope == null || !resource.equals(workloadCredentials.get(subjectToken))) {
                respond(exchange, 400, Json.createObjectBuilder().add("error", "invalid_grant").build().toString());
                return;
            }
            claims.subject(resource).audience(form.getOrDefault("audience", "edcv")).claim("scope", scope);
        } else {
            var clientId = form.get("client_id");
            var client = clientId == null ? null : clients.get(clientId);
            if (!"client_credentials".equals(form.get("grant_type")) || client == null || !client.secret().equals(form.get("client_secret"))) {
                respond(exchange, 401, Json.createObjectBuilder().add("error", "invalid_client").build().toString());
                return;
            }
            claims.subject(clientId).audience(client.audience());
        }

        var body = Json.createObjectBuilder()
                .add("access_token", sign(claims.build()))
                .add("token_type", "Bearer")
                .add("expires_in", 300)
                .build().toString();
        respond(exchange, 200, body);
    }

    /**
     * The tokens of the Management API v5 of a vanilla control plane, that trusts this server as it would trust jwtlet:
     * issued directly to the test, whose subject is the participant context, with the scope.
     */
    public OauthTokenProvider managementTokenProvider(String scope) {
        return new OauthTokenProvider() {
            @Override
            public String createToken(String participantContextId) {
                return sign(claims().subject(participantContextId).claim("scope", scope).build());
            }

            @Override
            public String createAdminToken() {
                return sign(claims().subject("admin-subject").claim("scope", "management-api:admin").build());
            }
        };
    }

    private JWTClaimsSet.Builder claims() {
        var now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(tokenUrl())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private String sign(JWTClaimsSet claims) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new RuntimeException(e);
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
