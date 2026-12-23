package eu.dataspace.connector.tests.feature;

import tools.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.DapsTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneDockerTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneTest;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.requestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.restassured.RestAssured.given;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.atomicConstraint;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.policy;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.COMPLETED;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.STARTED;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.ID;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.TYPE;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ManagementApiTransferTest {

    abstract class DapsSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("provider", "consumer");

        @RegisterExtension
        @Order(2)
        private static final SovityDapsExtension DAPS_EXTENSION = new SovityDapsExtension();

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        protected DapsSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER));
        }

        @Test
        void shouldNotOfferAssets_whenPolicyIsConstrained() {
            var assetId = UUID.randomUUID().toString();
            PROVIDER.createAsset(assetId, Collections.emptyMap(), Map.of("type", "HttpData", "baseUrl", "http://any"));
            var permission = createObjectBuilder()
                    .add("action", "use")
                    .add("constraint", atomicConstraint("REFERRING_CONNECTOR", "eq", "not-consumer"))
                    .build();
            var policyId = PROVIDER.createPolicyDefinition(policy(List.of(permission)));
            PROVIDER.createContractDefinition(assetId, UUID.randomUUID().toString(), policyId, policyId);

            var catalogDatasets = CONSUMER.getCatalogDatasets(PROVIDER);

            assertThat(catalogDatasets).satisfies(datasets -> {
                if (datasets != null) {
                    assertThat(datasets).noneSatisfy(dataset ->
                            assertThat(dataset.asJsonObject().getString(ID)).isEqualTo(assetId)
                    );
                }
            });
        }
    }

    @DapsTest
    @Nested
    class Daps extends DapsSetup {
    }

    @DockerTest
    @Nested
    class DapsDocker extends DapsSetup {
    }

    abstract class DcpSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        protected DcpSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER));
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    @DcpTest
    @Nested
    class Dcp extends DcpSetup {
    }

    @DockerTest
    @Nested
    class DcpDocker extends DcpSetup {
    }

    /**
     * DCP control planes without embedded data plane, whose transfers are run by standalone data planes
     * ({@code data-plane-standalone} launcher), talking to them through the Data Plane Signaling API.
     */
    abstract class DcpStandaloneDataPlaneSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider", "provider_dataplane", "consumer_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane PROVIDER_DATA_PLANE = new MdsDataPlane("provider_dataplane", PROVIDER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane CONSUMER_DATA_PLANE = new MdsDataPlane("consumer_dataplane", CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        protected DcpStandaloneDataPlaneSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER));
        }

        @Test
        void shouldRejectUnauthenticatedSignalingOnDataFlows() {
            given()
                    .contentType("application/json")
                    .body(Map.of("reason", "any"))
                    .when()
                    .post(PROVIDER_DATA_PLANE.getSignalingEndpoint() + "/any-flow-id/terminate")
                    .then()
                    .statusCode(401);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    @DataPlaneStandaloneTest
    @Nested
    class DcpStandaloneDataPlane extends DcpStandaloneDataPlaneSetup {
    }

    @DataPlaneStandaloneDockerTest
    @Nested
    class DcpStandaloneDataPlaneDocker extends DcpStandaloneDataPlaneSetup {
    }

    /**
     * As {@link DcpStandaloneDataPlane}, with the signaling authorized by the {@code oauth2_token_exchange} profile:
     * control planes and data planes exchange their workload credentials for tokens, as with jwtlet.
     */
    @DataPlaneStandaloneTest
    @Nested
    class DcpStandaloneDataPlaneTokenExchange extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider", "provider_dataplane", "consumer_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane PROVIDER_DATA_PLANE = new MdsDataPlane("provider_dataplane", PROVIDER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .tokenExchange();

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane CONSUMER_DATA_PLANE = new MdsDataPlane("consumer_dataplane", CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .tokenExchange();

        DcpStandaloneDataPlaneTokenExchange() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER));
        }

        @Test
        void shouldRejectUnauthenticatedSignalingOnDataFlows() {
            given()
                    .contentType("application/json")
                    .body(Map.of("reason", "any"))
                    .when()
                    .post(PROVIDER_DATA_PLANE.getSignalingEndpoint() + "/any-flow-id/terminate")
                    .then()
                    .statusCode(401);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    /**
     * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}), whose transfers are run by an
     * MDS standalone data plane registered on it. The scenarios run with the vanilla connector as provider and as
     * consumer, in the same environment.
     */
    @VanillaEdcTest
    @Nested
    @ParameterizedClass(name = "{0} provider, {1} consumer")
    @MethodSource("directions")
    class Vanilla extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "mds", "vanilla_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "mds", "vanilla");

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER);

        @RegisterExtension
        @Order(4)
        private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        Vanilla(Connector provider, Connector consumer) {
            super(provider, consumer);
        }

        static Stream<Arguments> directions() {
            var mds = Connector.of(MDS);
            var vanilla = Connector.of(VANILLA);
            return Stream.of(arguments(vanilla, mds), arguments(mds, vanilla));
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(MDS.getId(), MDS.getName());
            ISSUER.registerHolder(VANILLA.getId(), VANILLA.getName());
            IDENTITY_HUB.requestCredentialIssuance(MDS.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(VANILLA.getId(), ISSUER.did().get());
        }
    }

    abstract static class Tests {

        private final Connector provider;
        private final Connector consumer;

        protected Tests(Connector provider, Connector consumer) {
            this.provider = provider;
            this.consumer = consumer;
        }

        @Test
        void shouldSupportHttpPushTransfer() {
            var providerDataSource = new WireMockServer(Ports.getFreePort());
            providerDataSource.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
            providerDataSource.start();
            var consumerDataDestination = new WireMockServer(Ports.getFreePort());
            consumerDataDestination.stubFor(post(urlPathEqualTo("/destination")).willReturn(ok()));
            consumerDataDestination.start();
            Map<String, Object> dataAddressProperties = Map.of(
                    EDC_NAMESPACE + "type", "HttpData",
                    EDC_NAMESPACE + "baseUrl", "http://localhost:%s/source".formatted(providerDataSource.port())
            );

            var assetId = provider.createOffer(dataAddressProperties);

            var transferProcessId = consumer.requestAsset(provider, assetId, "HttpData-PUSH",
                    httpDataAddress("http://localhost:" + consumerDataDestination.port() + "/destination"), Json.createArrayBuilder().build());

            consumer.awaitTransfer(transferProcessId, COMPLETED);

            await().untilAsserted(() -> {
                providerDataSource.verify(anyRequestedFor(urlPathEqualTo("/source")));
                consumerDataDestination.verify(anyRequestedFor(urlPathEqualTo("/destination")).withRequestBody(equalTo("data")));
            });

            consumerDataDestination.stop();
            providerDataSource.stop();
        }

        @Test
        void shouldSupportHttpPullTransfer() throws IOException {
            var providerDataSource = new WireMockServer(Ports.getFreePort());
            providerDataSource.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
            providerDataSource.start();
            var consumerEdrReceiver = new WireMockServer(Ports.getFreePort());
            consumerEdrReceiver.stubFor(post(urlPathEqualTo("/edr")).willReturn(ok()));
            consumerEdrReceiver.start();
            Map<String, Object> dataAddressProperties = Map.of(
                    EDC_NAMESPACE + "type", "HttpData",
                    EDC_NAMESPACE + "baseUrl", "http://localhost:%s/source".formatted(providerDataSource.port())
            );

            var assetId = provider.createOffer(dataAddressProperties);

            var transferProcessId = consumer.requestAsset(provider, assetId, "HttpData-PULL", Map.of(), Json.createArrayBuilder()
                    .add(createCallback("http://localhost:%s/edr".formatted(consumerEdrReceiver.port()), true, Set.of("transfer.process.started")))
                    .build());

            consumer.awaitTransfer(transferProcessId, STARTED);

            var edrRequests = await().until(() -> consumerEdrReceiver.findRequestsMatching(requestedFor("POST", urlPathEqualTo("/edr")).build()), it -> !it.getRequests().isEmpty());

            var edr = new ObjectMapper().readTree(edrRequests.getRequests().get(0).getBody()).get("payload").get("dataAddress").get("properties");

            var endpoint = edr.get(EDC_NAMESPACE + "endpoint").asText();
            var authCode = edr.get(EDC_NAMESPACE + "authorization").asText();

            var body = given()
                    .header("Authorization", authCode)
                    .when()
                    .get(endpoint)
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200)
                    .extract().body().asString();

            assertThat(body).isEqualTo("data");

            consumerEdrReceiver.stop();
            providerDataSource.stop();
        }

        @Test
        void shouldSupportOauth2OnProviderSide() {
            var sourceBackend = new WireMockServer(Ports.getFreePort());
            sourceBackend.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
            sourceBackend.start();
            var oauth2server = new WireMockServer(Ports.getFreePort());
            oauth2server.stubFor(post(urlPathEqualTo("/token")).willReturn(jsonResponse(Map.of("access_token", "token"), 200)));
            oauth2server.start();
            var destinationBackend = new WireMockServer(Ports.getFreePort());
            destinationBackend.stubFor(post(urlPathEqualTo("/destination")).willReturn(ok()));
            destinationBackend.start();

            var clientSecretKey = UUID.randomUUID().toString();
            provider.storeSecret(clientSecretKey, "clientSecretValue");

            Map<String, Object> dataSource = Map.of(
                    EDC_NAMESPACE + "type", "HttpData",
                    EDC_NAMESPACE + "baseUrl", "http://localhost:%s/source".formatted(sourceBackend.port()),
                    EDC_NAMESPACE + "oauth2:clientId", "clientId",
                    EDC_NAMESPACE + "oauth2:clientSecretKey", clientSecretKey,
                    EDC_NAMESPACE + "oauth2:tokenUrl", "http://localhost:%s/token".formatted(oauth2server.port())
            );

            var assetId = provider.createOffer(dataSource);

            var transferProcessId = consumer.requestAsset(provider, assetId, "HttpData-PUSH",
                    httpDataAddress("http://localhost:" + destinationBackend.port() + "/destination"), Json.createArrayBuilder().build());

            consumer.awaitTransfer(transferProcessId, COMPLETED);

            oauth2server.verify(anyRequestedFor(urlPathEqualTo("/token"))
                    .withRequestBody(equalTo("grant_type=client_credentials&client_secret=clientSecretValue&client_id=clientId")));
            sourceBackend.verify(anyRequestedFor(urlPathEqualTo("/source")).withHeader("Authorization", equalTo("Bearer token")));
            destinationBackend.verify(anyRequestedFor(urlPathEqualTo("/destination")).withRequestBody(equalTo("data")));

            oauth2server.stop();
            sourceBackend.stop();
            destinationBackend.stop();
        }

        JsonObject createCallback(String url, boolean transactional, Set<String> events) {
            return Json.createObjectBuilder()
                    .add(TYPE, "CallbackAddress")
                    .add("transactional", transactional)
                    .add("uri", url)
                    .add("events", events
                            .stream()
                            .collect(Json::createArrayBuilder, JsonArrayBuilder::add, JsonArrayBuilder::add)
                            .build())
                    .build();
        }

        private Map<String, Object> httpDataAddress(String baseUrl) {
            return Map.of(
                    EDC_NAMESPACE + "type", "HttpData",
                    EDC_NAMESPACE + "baseUrl", baseUrl
            );
        }
    }

}
