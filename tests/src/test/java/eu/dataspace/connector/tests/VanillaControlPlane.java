package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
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
import org.testcontainers.utility.MountableFile;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static java.util.Map.entry;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;
import static org.eclipse.edc.junit.testfixtures.TestUtils.findBuildRoot;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * A "vanilla" EDC control plane: the upstream Docker image ({@code ghcr.io/eclipse-edc/controlplane}), with no MDS
 * extension, configured only through its settings and its Management API, as an operator of another dataspace
 * participant would do.
 * <p>
 * The image is a virtual control plane: it hosts a single participant context, that uses DCP with the MDS wallet
 * and trusts the MDS issuer. Its Management API (v5) is authenticated by OAuth2 tokens of the mock authorization
 * server, as it would be by jwtlet: the ones the tests sign, and the ones the data plane observer exchanges.
 */
public class VanillaControlPlane implements SignalingControlPlane, BeforeAllCallback, AfterAllCallback, AfterEachCallback {

    /**
     * The scope of the Management API tokens of the tests, and of the data plane observer.
     */
    /**
     * The MDS management context, that defines the prefixes of the MDS asset properties.
     */
    public static final String MDS_MANAGEMENT_CONTEXT = "https://w3id.org/mobility-dataspace/connector/management/v1";
    public static final String MANAGEMENT_SCOPE = "management-api:read management-api:write";
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(30);
    /**
     * The MDS JSON-LD contexts, cached by the control plane as the MDS connector does, by alias: the MDS terms of the
     * Management API requests (asset properties, policy constraints) resolve without fetching them.
     */
    private static final Map<String, Map.Entry<String, String>> MDS_CONTEXTS = Map.of(
            "mds-management", entry(MDS_MANAGEMENT_CONTEXT, "mds-management-context-v1.jsonld"),
            "mds-policy", entry(Connector.MDS_POLICY_CONTEXT, "mds-policy-context-2026-1.jsonld"));
    private static final String MDS_CONTEXTS_FOLDER = "extensions/management-jsonld-context/src/main/resources/document/";

    private final String name;
    private final String participantContextId = UUID.randomUUID().toString();
    private final VaultExtension vault;
    private final Wallet wallet;
    private final LazySupplier<String> issuerDid;
    private final LazySupplier<String> did;
    private final LazySupplier<URI> managementEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/management"));
    private final LazySupplier<URI> protocolEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/protocol"));
    private final LazySupplier<URI> signalingEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/signaling"));
    private final SignalingAuthorizationServerExtension authorizationServer;
    private final EventReceiver eventReceiver = new EventReceiver();
    private final List<Supplier<JsonObject>> callbacks = new ArrayList<>();
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private GenericContainer<?> container;
    private ManagementApiClientV5 client;

    public VanillaControlPlane(String name, VaultExtension vault, Wallet wallet, LazySupplier<String> issuerDid,
                               SignalingAuthorizationServerExtension authorizationServer) {
        this.name = name;
        this.authorizationServer = authorizationServer;
        this.vault = vault;
        this.wallet = wallet;
        this.issuerDid = issuerDid;
        this.did = wallet.didFor(name);
    }

    /**
     * Adds a callback address to the participant context ones, e.g. the data plane observer one: it must be called
     * before the control plane boots.
     */
    public VanillaControlPlane callback(Supplier<JsonObject> callbackAddress) {
        callbacks.add(callbackAddress);
        return this;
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
        client = new ManagementApiClientV5(authorizationServer.managementTokenProvider(MANAGEMENT_SCOPE), managementEndpoint);

        container = new GenericContainer<>(DockerImages.fromDockerfile("vanilla-edc/Dockerfile"))
                .withNetworkMode("host")
                .withEnv(runtimeConfiguration().getEntries())
                .withLogConsumer(frame -> System.out.print("[" + name + "] " + frame.getUtf8String()))
                .waitingFor(Wait.forLogMessage("(?s).*Runtime .* ready.*", 1).withStartupTimeout(Duration.ofMinutes(3)));
        MDS_CONTEXTS.values().forEach(document -> container.withCopyFileToContainer(
                MountableFile.forHostPath(findBuildRoot().toPath().resolve(MDS_CONTEXTS_FOLDER + document.getValue())), contextPath(document.getValue())));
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

    /**
     * The base URL of the Management API, without version.
     */
    public URI getManagementEndpoint() {
        return managementEndpoint.get();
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

                // the Management API accepts the tokens of the mock authorization server
                entry("edc.iam.oauth2.issuer", authorizationServer.tokenUrl()),
                entry("edc.iam.oauth2.jwks.url", authorizationServer.jwksUrl()),

                // DCP
                entry("edc.iam.did.web.use.https", "false"),
                entry("edc.iam.trustedissuer.issuer.id", issuerDid.get()),
                entry("edc.iam.trustedissuer.issuer.supportedtypes", "[\"MembershipCredential\", \"GroupMembershipCredential\"]"),
                entry("edc.iam.dcp.scopes.membership.id", "membership"),
                entry("edc.iam.dcp.scopes.membership.type", "DEFAULT"),
                entry("edc.iam.dcp.scopes.membership.value", "org.eclipse.dspace.dcp.vc.type:MembershipCredential:read"),
                // the GroupMembershipCredential is presented only on the requests on a policy with an MDS Group constraint
                entry("edc.iam.dcp.scopes.group.id", "group"),
                entry("edc.iam.dcp.scopes.group.type", "POLICY"),
                entry("edc.iam.dcp.scopes.group.prefix.mapping", "https://w3id.org/mobility-dataspace/2026/1/policy/Group"),
                entry("edc.iam.dcp.scopes.group.value", "org.eclipse.dspace.dcp.vc.type:GroupMembershipCredential:read"),

                entry("edc.feature.vault", "hashicorp")
        )).merge(vault.getConfig(name)).merge(mdsContextsConfiguration());
        return configurationProviders.stream().map(Supplier::get).reduce(configuration, Config::merge);
    }

    /**
     * The MDS contexts cached from the files copied in the container.
     */
    private static Config mdsContextsConfiguration() {
        var settings = new HashMap<String, String>();
        MDS_CONTEXTS.forEach((alias, context) -> {
            settings.put("edc.jsonld.document.%s.url".formatted(alias), context.getKey());
            settings.put("edc.jsonld.document.%s.path".formatted(alias), contextPath(context.getValue()));
        });
        return ConfigFactory.fromMap(settings);
    }

    private static String contextPath(String file) {
        return "/tmp/" + file;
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
                "edc.callbacks", callbackAddresses().toString()
        );
    }

    /**
     * The contract events, as the MDS connectors send them to their default callback, and the added callbacks.
     */
    private JsonArray callbackAddresses() {
        var addresses = createArrayBuilder()
                .add(createObjectBuilder()
                        .add("uri", eventReceiver.getUrl())
                        .add("events", createArrayBuilder().add("contract"))
                        .add("transactional", true));
        callbacks.forEach(callback -> addresses.add(callback.get()));
        return addresses.build();
    }

    private String stsClientSecretAlias() {
        return participantContextId + "-sts-client-secret";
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
