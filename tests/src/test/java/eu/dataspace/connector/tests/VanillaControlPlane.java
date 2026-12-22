package eu.dataspace.connector.tests;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import jakarta.json.JsonObject;
import org.eclipse.edc.api.authentication.OauthServer;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.ManagementApiClientV5;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static java.util.Map.entry;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * A "vanilla" EDC control plane: the upstream Docker image ({@code ghcr.io/eclipse-edc/controlplane}), with no MDS
 * extension, configured only through its settings and its Management API, as an operator of another dataspace
 * participant would do.
 * <p>
 * The image is a virtual control plane: it hosts a single participant context, that uses DCP with the MDS wallet
 * and trusts the MDS issuer. Its Management API (v5) is authenticated by OAuth2 tokens, signed here by a key whose
 * JWKS is served by a mock authorization server.
 */
public class VanillaControlPlane implements SignalingControlPlane, BeforeAllCallback, AfterAllCallback, AfterEachCallback {

    private static final String OAUTH2_ISSUER = "vanilla-management-issuer";
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(30);

    private final String name;
    private final String participantContextId = UUID.randomUUID().toString();
    private final VaultExtension vault;
    private final Wallet wallet;
    private final LazySupplier<String> issuerDid;
    private final LazySupplier<String> did;
    private final LazySupplier<URI> managementEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/management"));
    private final LazySupplier<URI> protocolEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/protocol"));
    private final LazySupplier<URI> signalingEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/signaling"));
    private final EventReceiver eventReceiver = new EventReceiver();
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private WireMockServer authorizationServer;
    private GenericContainer<?> container;
    private ManagementApiClientV5 client;

    public VanillaControlPlane(String name, VaultExtension vault, Wallet wallet, LazySupplier<String> issuerDid) {
        this.name = name;
        this.vault = vault;
        this.wallet = wallet;
        this.issuerDid = issuerDid;
        this.did = wallet.didFor(name);
    }

    /**
     * Adds settings to the runtime ones, e.g. the policy monitor period.
     */
    public VanillaControlPlane configurationProvider(Supplier<Config> configurationProvider) {
        configurationProviders.add(configurationProvider);
        return this;
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        var signingKey = generateSigningKey();
        authorizationServer = new WireMockServer(options().dynamicPort());
        authorizationServer.stubFor(get(urlPathEqualTo("/.well-known/jwks"))
                .willReturn(okJson(new JWKSet(signingKey.toPublicJWK()).toString())));
        authorizationServer.start();

        client = new ManagementApiClientV5(
                new OauthServer(signingKey, OAUTH2_ISSUER, "management-api:read management-api:write"),
                managementEndpoint);

        container = new GenericContainer<>(DockerImages.fromDockerfile("vanilla-edc/Dockerfile"))
                .withNetworkMode("host")
                .withEnv(runtimeConfiguration().getEntries())
                .withLogConsumer(frame -> System.out.print("[" + name + "] " + frame.getUtf8String()))
                .waitingFor(Wait.forLogMessage("(?s).*Runtime .* ready.*", 1).withStartupTimeout(Duration.ofMinutes(3)));
        container.start();
        eventReceiver.start();

        vault.storeSecret(name, stsClientSecretAlias(), wallet.clientCredentials(did.get()).clientSecret());
        client.createParticipant(participantContextId, did.get(), participantConfiguration());
    }

    @Override
    public void afterAll(ExtensionContext context) {
        if (container != null) {
            container.stop();
        }
        if (authorizationServer != null) {
            authorizationServer.stop();
        }
        eventReceiver.stop();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        eventReceiver.clear();
    }

    /**
     * Waits for a contract event of the participant context, sent to the callback address in its configuration.
     */
    public JsonObject waitForEvent(String eventType) {
        return eventReceiver.waitForEvent(eventType, EVENT_TIMEOUT);
    }

    public ManagementApiClientV5 client() {
        return client;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getId() {
        return did.get();
    }

    @Override
    public String getParticipantContextId() {
        return participantContextId;
    }

    /**
     * Stores a secret in the vault folder of the control plane, that its data planes share.
     */
    public void storeSecret(String key, String value) {
        vault.storeSecret(name, key, value);
    }

    /**
     * The DSP endpoint of the participant context: {@code <protocol>/<participant context id>/<dataspace profile>}.
     */
    public String getProtocolUrl() {
        return protocolEndpoint.get() + "/" + participantContextId + "/" + DEFAULT_PROFILE_ID;
    }

    /**
     * The vanilla participant as counter party of the catalog, negotiation and transfer requests of an
     * {@link MdsParticipant}, that only needs its id and its DSP endpoint.
     */
    public Participant asCounterParty() {
        return new DspCounterParty(getId(), name, getProtocolUrl());
    }

    @Override
    public URI getSignalingEndpoint() {
        return signalingEndpoint.get();
    }

    @Override
    public void registerDataPlane(Map<String, Object> registration) {
        client.baseManagementRequest(participantContextId)
                .contentType(JSON)
                .body(registration)
                .put("/v5/participants/{participantContextId}/dataplanes", participantContextId)
                .then()
                .log().ifValidationFails()
                .statusCode(200);
    }

    /**
     * The settings of the runtime, shared by all its participant contexts.
     */
    private Config runtimeConfiguration() {
        var configuration = ConfigFactory.fromMap(Map.ofEntries(
                entry("web.http.port", String.valueOf(getFreePort())),
                entry("web.http.path", "/api"),
                entry("web.http.management.port", String.valueOf(managementEndpoint.get().getPort())),
                entry("web.http.management.path", managementEndpoint.get().getPath()),
                entry("web.http.protocol.port", String.valueOf(protocolEndpoint.get().getPort())),
                entry("web.http.protocol.path", protocolEndpoint.get().getPath()),
                entry("web.http.signaling.port", String.valueOf(signalingEndpoint.get().getPort())),
                entry("web.http.signaling.path", signalingEndpoint.get().getPath()),
                entry("web.http.version.port", String.valueOf(getFreePort())),
                entry("web.http.version.path", "/version"),

                // the protocol webhook is advertised per participant context
                entry("edc.dsp.callback.virtual", "true"),

                // the Management API accepts the tokens signed by the mock authorization server
                entry("edc.iam.oauth2.issuer", OAUTH2_ISSUER),
                entry("edc.iam.oauth2.jwks.url", authorizationServer.baseUrl() + "/.well-known/jwks"),

                // DCP
                entry("edc.iam.did.web.use.https", "false"),
                entry("edc.iam.trustedissuer.issuer.id", issuerDid.get()),
                entry("edc.iam.trustedissuer.issuer.supportedtypes", "[\"MembershipCredential\"]"),
                entry("edc.iam.dcp.scopes.membership.id", "membership"),
                entry("edc.iam.dcp.scopes.membership.type", "DEFAULT"),
                entry("edc.iam.dcp.scopes.membership.value", "org.eclipse.dspace.dcp.vc.type:MembershipCredential:read"),

                entry("edc.feature.vault", "hashicorp")
        )).merge(vault.getConfig(name));
        return configurationProviders.stream().map(Supplier::get).reduce(configuration, Config::merge);
    }

    /**
     * The settings of the participant context, stored through the Management API.
     */
    private Map<String, String> participantConfiguration() {
        return Map.of(
                // the DSP 2025-1 profile that every runtime registers by default, as the MDS connectors speak it
                "edc.dataspace.profiles", DEFAULT_PROFILE_ID,
                "edc.iam.issuer.id", did.get(),
                "edc.iam.sts.oauth.client.id", did.get(),
                "edc.iam.sts.oauth.client.secret.alias", stsClientSecretAlias(),
                "edc.iam.sts.oauth.token.url", wallet.tokenEndpoint(),
                // the contract events, as the MDS connectors send them to their default callback
                "edc.callbacks", createArrayBuilder()
                        .add(createObjectBuilder()
                                .add("uri", eventReceiver.getUrl())
                                .add("events", createArrayBuilder().add("contract"))
                                .add("transactional", true))
                        .build().toString()
        );
    }

    private String stsClientSecretAlias() {
        return participantContextId + "-sts-client-secret";
    }

    private static ECKey generateSigningKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new RuntimeException(e);
        }
    }

    private static class DspCounterParty extends Participant {

        private final String protocolUrl;

        DspCounterParty(String id, String name, String protocolUrl) {
            this.id = id;
            this.name = name;
            this.protocolUrl = protocolUrl;
        }

        @Override
        public String getProtocolUrl() {
            return protocolUrl;
        }
    }
}
