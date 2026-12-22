package eu.dataspace.connector.tests.feature;

import com.github.tomakehurst.wiremock.WireMockServer;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.JsonArray;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.AssetDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PermissionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDefinitionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDto;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.support.ParameterDeclarations;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.requestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.policy;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.COMPLETED;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.STARTED;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}) in the same DCP dataspace: same
 * issuer, each with its own DID in the MDS wallet. Each one plays both the consumer and the provider role. The vanilla
 * control plane has no data plane of its own: its transfers are run by an MDS standalone data plane, registered on it
 * through its Management API.
 */
@VanillaEdcTest
class VanillaEdcInteroperabilityTest {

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
    private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did());

    @RegisterExtension
    @Order(4)
    private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

    @BeforeAll
    static void setUp() {
        ISSUER.registerAttestationAndCredentialDefinition();
        ISSUER.registerHolder(MDS.getId(), MDS.getName());
        ISSUER.registerHolder(VANILLA.getId(), VANILLA.getName());
        IDENTITY_HUB.requestCredentialIssuance(MDS.getId(), ISSUER.did().get());
        IDENTITY_HUB.requestCredentialIssuance(VANILLA.getId(), ISSUER.did().get());
    }

    @ParameterizedTest(name = "{0} consumer, {1} provider")
    @ArgumentsSource(Directions.class)
    void shouldNegotiateContract(Connector consumer, Connector provider) {
        var assetId = provider.createOffer("http://localhost/any");

        var agreementId = consumer.negotiate(provider, assetId);

        assertThat(consumer.agreementAssetId(agreementId)).isEqualTo(assetId);
    }

    @ParameterizedTest(name = "{0} consumer, {1} provider")
    @ArgumentsSource(Directions.class)
    void shouldSupportHttpPushTransfer(Connector consumer, Connector provider) {
        var providerDataSource = dataSource();
        var consumerDataDestination = new WireMockServer(Ports.getFreePort());
        consumerDataDestination.stubFor(post(urlPathEqualTo("/destination")).willReturn(ok()));
        consumerDataDestination.start();

        var assetId = provider.createOffer("http://localhost:%s/source".formatted(providerDataSource.port()));
        var agreementId = consumer.negotiate(provider, assetId);

        var transferProcessId = consumer.startTransfer(provider, agreementId, "HttpData-PUSH", Map.of(
                EDC_NAMESPACE + "type", "HttpData",
                EDC_NAMESPACE + "baseUrl", "http://localhost:%s/destination".formatted(consumerDataDestination.port())
        ), createArrayBuilder().build());

        consumer.awaitTransfer(transferProcessId, COMPLETED);
        await().untilAsserted(() -> {
            providerDataSource.verify(anyRequestedFor(urlPathEqualTo("/source")));
            consumerDataDestination.verify(anyRequestedFor(urlPathEqualTo("/destination")).withRequestBody(equalTo("data")));
        });

        consumerDataDestination.stop();
        providerDataSource.stop();
    }

    @ParameterizedTest(name = "{0} consumer, {1} provider")
    @ArgumentsSource(Directions.class)
    void shouldSupportHttpPullTransfer(Connector consumer, Connector provider) throws IOException {
        var providerDataSource = dataSource();
        var consumerEdrReceiver = new WireMockServer(Ports.getFreePort());
        consumerEdrReceiver.stubFor(post(urlPathEqualTo("/edr")).willReturn(ok()));
        consumerEdrReceiver.start();

        var assetId = provider.createOffer("http://localhost:%s/source".formatted(providerDataSource.port()));
        var agreementId = consumer.negotiate(provider, assetId);

        var transferProcessId = consumer.startTransfer(provider, agreementId, "HttpData-PULL", Map.of(), createArrayBuilder()
                .add(createObjectBuilder()
                        .add("@type", "CallbackAddress")
                        .add("uri", "http://localhost:%s/edr".formatted(consumerEdrReceiver.port()))
                        .add("events", createArrayBuilder().add("transfer.process.started"))
                        .add("transactional", true))
                .build());

        consumer.awaitTransfer(transferProcessId, STARTED);

        var edrRequests = await().until(() -> consumerEdrReceiver.findRequestsMatching(requestedFor("POST", urlPathEqualTo("/edr")).build()), it -> !it.getRequests().isEmpty());
        var edr = new ObjectMapper().readTree(edrRequests.getRequests().getFirst().getBody()).get("payload").get("dataAddress").get("properties");
        var endpoint = edr.get(EDC_NAMESPACE + "endpoint").asText();
        var authorization = edr.get(EDC_NAMESPACE + "authorization").asText();

        var body = given()
                .header("Authorization", authorization)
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

    private static WireMockServer dataSource() {
        var dataSource = new WireMockServer(Ports.getFreePort());
        dataSource.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
        dataSource.start();
        return dataSource;
    }

    /**
     * Every test runs once with the vanilla connector as consumer of the MDS one, and once the other way around.
     */
    private static class Directions implements ArgumentsProvider {
        @Override
        public Stream<? extends Arguments> provideArguments(ParameterDeclarations parameters, ExtensionContext context) {
            var mds = new MdsConnector(MDS);
            var vanilla = new VanillaConnector(VANILLA);
            return Stream.of(arguments(vanilla, mds), arguments(mds, vanilla));
        }
    }

    /**
     * What the tests do with a connector, through its own Management API: v4 for MDS, v5 for vanilla.
     */
    private interface Connector {

        /**
         * The connector as counter party of the DSP requests: its id and DSP endpoint.
         */
        Participant counterParty();

        /**
         * Offers an {@code HttpData} asset with a policy that permits the use with no constraint: the Management API v5
         * rejects contract requests on a policy with no rule.
         */
        String createOffer(String sourceBaseUrl);

        /**
         * Negotiates a contract on the provider asset, returning the local id of the agreement: in EDC 1.0 each side has
         * its own, the shared one is {@code agreementId}.
         */
        String negotiate(Connector provider, String assetId);

        String agreementAssetId(String agreementId);

        /**
         * Starts a transfer: the destination properties, if any, are passed to the data planes as
         * {@code dataplaneMetadata} properties.
         */
        String startTransfer(Connector provider, String agreementId, String transferType, Map<String, Object> destination, JsonArray callbacks);

        void awaitTransfer(String transferProcessId, TransferProcessStates state);
    }

    private record MdsConnector(MdsParticipant participant) implements Connector {

        @Override
        public Participant counterParty() {
            return participant;
        }

        @Override
        public String createOffer(String sourceBaseUrl) {
            var assetId = UUID.randomUUID().toString();
            participant.createAsset(assetId, Map.of(), Map.of(
                    EDC_NAMESPACE + "type", "HttpData",
                    EDC_NAMESPACE + "baseUrl", sourceBaseUrl
            ));
            var policyId = participant.createPolicyDefinition(policy(List.of(createObjectBuilder().add("action", "use").build())));
            participant.createContractDefinition(assetId, UUID.randomUUID().toString(), policyId, policyId);
            return assetId;
        }

        @Override
        public String negotiate(Connector provider, String assetId) {
            var negotiationId = participant.initContractNegotiation(provider.counterParty(), assetId);
            await().untilAsserted(() -> assertThat(participant.getContractNegotiationState(negotiationId)).isEqualTo(FINALIZED.name()));
            return participant.getContractNegotiation(negotiationId).getString("contractAgreementId");
        }

        @Override
        public String agreementAssetId(String agreementId) {
            return participant.getContractAgreement(agreementId).getString("assetId");
        }

        @Override
        public String startTransfer(Connector provider, String agreementId, String transferType, Map<String, Object> destination, JsonArray callbacks) {
            var dataDestination = destination.isEmpty() ? null : createObjectBuilder(destination).build();
            return participant.initiateTransfer(provider.counterParty(), agreementId, null, dataDestination, transferType, callbacks);
        }

        @Override
        public void awaitTransfer(String transferProcessId, TransferProcessStates state) {
            participant.awaitTransferToBeInState(transferProcessId, state);
        }

        @Override
        public String toString() {
            return "MDS";
        }
    }

    private record VanillaConnector(VanillaControlPlane controlPlane) implements Connector {

        @Override
        public Participant counterParty() {
            return controlPlane.asCounterParty();
        }

        /**
         * The source data address is the asset {@code dataplaneMetadata}, that the control plane passes to its data
         * plane.
         */
        @Override
        public String createOffer(String sourceBaseUrl) {
            var asset = new AssetDto(UUID.randomUUID().toString(), Map.of(), Map.of(), Map.of(
                    "@type", "DataplaneMetadata",
                    "properties", Map.of(
                            EDC_NAMESPACE + "type", "HttpData",
                            EDC_NAMESPACE + "baseUrl", sourceBaseUrl
                    )
            ));
            var policy = new PolicyDefinitionDto(new PolicyDto(List.of(new PermissionDto())));
            return controlPlane.client().setupResources(controlPlane.getParticipantContextId(), asset, policy, policy);
        }

        @Override
        public String negotiate(Connector provider, String assetId) {
            var client = controlPlane.client();
            var context = controlPlane.getParticipantContextId();
            var providerAddress = provider.counterParty().getProtocolUrl();
            var providerId = provider.counterParty().getId();

            var dataset = client.fetchDataset(context, DEFAULT_PROFILE_ID, assetId, providerAddress, providerId);
            assertThat(dataset.offers()).isNotEmpty();

            var negotiationId = client.initContractNegotiation(context, DEFAULT_PROFILE_ID, assetId,
                    dataset.offers().getFirst(), providerAddress, providerId);
            client.waitForContractNegotiationState(context, negotiationId, FINALIZED.name());

            return client.negotiations().getNegotiation(context, negotiationId).getContractAgreementId();
        }

        @Override
        public String agreementAssetId(String agreementId) {
            return controlPlane.client().baseManagementRequest(controlPlane.getParticipantContextId())
                    .get("/v5/participants/{participantContextId}/contractagreements/{id}", controlPlane.getParticipantContextId(), agreementId)
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200)
                    .extract().jsonPath().getString("assetId");
        }

        @Override
        public String startTransfer(Connector provider, String agreementId, String transferType, Map<String, Object> destination, JsonArray callbacks) {
            var request = createObjectBuilder()
                    .add("@context", createArrayBuilder().add("https://w3id.org/edc/connector/management/v2"))
                    .add("@type", "TransferRequest")
                    .add("profile", DEFAULT_PROFILE_ID)
                    .add("counterPartyAddress", provider.counterParty().getProtocolUrl())
                    .add("contractId", agreementId)
                    .add("transferType", transferType)
                    .add("dataplaneMetadata", createObjectBuilder()
                            .add("@type", "DataplaneMetadata")
                            .add("properties", createObjectBuilder(destination)))
                    .add("callbackAddresses", callbacks)
                    .build();

            return controlPlane.client().baseManagementRequest(controlPlane.getParticipantContextId())
                    .contentType(JSON)
                    .body(request.toString())
                    .post("/v5/participants/{participantContextId}/transferprocesses", controlPlane.getParticipantContextId())
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200)
                    .extract().jsonPath().getString("@id");
        }

        @Override
        public void awaitTransfer(String transferProcessId, TransferProcessStates state) {
            controlPlane.client().waitTransferInState(controlPlane.getParticipantContextId(), transferProcessId, state);
        }

        @Override
        public String toString() {
            return "vanilla";
        }
    }

}
