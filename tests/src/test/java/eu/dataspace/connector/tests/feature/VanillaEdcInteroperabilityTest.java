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
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonValue;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

/**
 * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}) in the same DCP dataspace: same
 * issuer, each with its own DID in the MDS wallet. The vanilla control plane has no data plane of its own: its transfers
 * are run by an MDS standalone data plane, registered on it through its Management API.
 */
@VanillaEdcTest
class VanillaEdcInteroperabilityTest {

    @RegisterExtension
    @Order(0)
    private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

    @RegisterExtension
    @Order(0)
    private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "provider", "vanilla_dataplane");

    @RegisterExtension
    @Order(1)
    private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

    @RegisterExtension
    @Order(1)
    private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

    @RegisterExtension
    @Order(2)
    private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "provider", "vanilla");

    @RegisterExtension
    @Order(3)
    private static final MdsParticipant MDS_PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

    @RegisterExtension
    @Order(3)
    private static final VanillaControlPlane VANILLA_CONSUMER = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did());

    @RegisterExtension
    @Order(4)
    private static final MdsDataPlane VANILLA_CONSUMER_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA_CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

    @BeforeAll
    static void setUp() {
        ISSUER.registerAttestationAndCredentialDefinition();
        ISSUER.registerHolder(MDS_PROVIDER.getId(), MDS_PROVIDER.getName());
        ISSUER.registerHolder(VANILLA_CONSUMER.getId(), VANILLA_CONSUMER.getName());
        IDENTITY_HUB.requestCredentialIssuance(MDS_PROVIDER.getId(), ISSUER.did().get());
        IDENTITY_HUB.requestCredentialIssuance(VANILLA_CONSUMER.getId(), ISSUER.did().get());
    }

    @Test
    void vanillaConsumer_shouldNegotiateContract_withMdsProvider() {
        var assetId = createOffer(MDS_PROVIDER, "http://localhost/any");

        var negotiationId = negotiate(assetId);

        // the provider negotiation is correlated to the consumer one through the DSP process ids
        assertThat(MDS_PROVIDER.getContractNegotiationsWith(VANILLA_CONSUMER.getId()))
                .map(JsonValue::asJsonObject)
                .filteredOn(negotiation -> negotiationId.equals(negotiation.getString("correlationId")))
                .singleElement()
                .satisfies(negotiation -> {
                    assertThat(negotiation.getString("state")).isEqualTo(FINALIZED.name());
                    assertThat(negotiation.getString("assetId")).isEqualTo(assetId);
                });
    }

    @Test
    void vanillaConsumer_shouldReceiveHttpPushTransfer_fromMdsProvider() {
        var providerDataSource = new WireMockServer(Ports.getFreePort());
        providerDataSource.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
        providerDataSource.start();
        var consumerDataDestination = new WireMockServer(Ports.getFreePort());
        consumerDataDestination.stubFor(post(urlPathEqualTo("/destination")).willReturn(ok()));
        consumerDataDestination.start();

        var assetId = createOffer(MDS_PROVIDER, "http://localhost:%s/source".formatted(providerDataSource.port()));
        var agreementId = agreementId(negotiate(assetId));

        var transferProcessId = startTransfer(agreementId, "HttpData-PUSH", Map.of(
                EDC_NAMESPACE + "type", "HttpData",
                EDC_NAMESPACE + "baseUrl", "http://localhost:%s/destination".formatted(consumerDataDestination.port())
        ));

        VANILLA_CONSUMER.client().waitTransferInState(VANILLA_CONSUMER.getParticipantContextId(), transferProcessId, COMPLETED);
        await().untilAsserted(() -> {
            providerDataSource.verify(anyRequestedFor(urlPathEqualTo("/source")));
            consumerDataDestination.verify(anyRequestedFor(urlPathEqualTo("/destination")).withRequestBody(equalTo("data")));
        });

        consumerDataDestination.stop();
        providerDataSource.stop();
    }

    @Test
    void vanillaConsumer_shouldPullData_fromMdsProvider() throws IOException {
        var providerDataSource = new WireMockServer(Ports.getFreePort());
        providerDataSource.stubFor(get(urlPathEqualTo("/source")).willReturn(ok("data")));
        providerDataSource.start();
        var consumerEdrReceiver = new WireMockServer(Ports.getFreePort());
        consumerEdrReceiver.stubFor(post(urlPathEqualTo("/edr")).willReturn(ok()));
        consumerEdrReceiver.start();

        var assetId = createOffer(MDS_PROVIDER, "http://localhost:%s/source".formatted(providerDataSource.port()));
        var agreementId = agreementId(negotiate(assetId));

        var transferProcessId = startTransfer(agreementId, "HttpData-PULL", Map.of(), createArrayBuilder()
                .add(createObjectBuilder()
                        .add("@type", "CallbackAddress")
                        .add("uri", "http://localhost:%s/edr".formatted(consumerEdrReceiver.port()))
                        .add("events", createArrayBuilder().add("transfer.process.started"))
                        .add("transactional", true)));

        VANILLA_CONSUMER.client().waitTransferInState(VANILLA_CONSUMER.getParticipantContextId(), transferProcessId, STARTED);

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

    /**
     * Negotiates a contract on the asset from the vanilla consumer, returning the consumer negotiation id once
     * finalized.
     */
    private String negotiate(String assetId) {
        var client = VANILLA_CONSUMER.client();
        var consumerContext = VANILLA_CONSUMER.getParticipantContextId();

        var dataset = client.fetchDataset(consumerContext, DEFAULT_PROFILE_ID, assetId, MDS_PROVIDER.getProtocolUrl(), MDS_PROVIDER.getId());

        assertThat(dataset.id()).isEqualTo(assetId);
        assertThat(dataset.offers()).isNotEmpty();

        var negotiationId = client.initContractNegotiation(consumerContext, DEFAULT_PROFILE_ID, assetId,
                dataset.offers().getFirst(), MDS_PROVIDER.getProtocolUrl(), MDS_PROVIDER.getId());

        client.waitForContractNegotiationState(consumerContext, negotiationId, FINALIZED.name());
        return negotiationId;
    }

    /**
     * The id of the agreement of the negotiation on the vanilla consumer: its own id, that differs from the provider one.
     */
    private String agreementId(String negotiationId) {
        return VANILLA_CONSUMER.client().negotiations()
                .getNegotiation(VANILLA_CONSUMER.getParticipantContextId(), negotiationId)
                .getContractAgreementId();
    }

    /**
     * Starts a transfer from the vanilla consumer, through the Management API v5: the destination, if any, is passed to
     * the data planes as {@code dataplaneMetadata} properties.
     */
    private String startTransfer(String agreementId, String transferType, Map<String, Object> destination) {
        return startTransfer(agreementId, transferType, destination, createArrayBuilder());
    }

    private String startTransfer(String agreementId, String transferType, Map<String, Object> destination, JsonArrayBuilder callbackAddresses) {
        var request = createObjectBuilder()
                .add("@context", createArrayBuilder().add("https://w3id.org/edc/connector/management/v2"))
                .add("@type", "TransferRequest")
                .add("profile", DEFAULT_PROFILE_ID)
                .add("counterPartyAddress", MDS_PROVIDER.getProtocolUrl())
                .add("contractId", agreementId)
                .add("transferType", transferType)
                .add("dataplaneMetadata", createObjectBuilder()
                        .add("@type", "DataplaneMetadata")
                        .add("properties", createObjectBuilder(destination)))
                .add("callbackAddresses", callbackAddresses)
                .build();

        return VANILLA_CONSUMER.client().baseManagementRequest(VANILLA_CONSUMER.getParticipantContextId())
                .contentType(JSON)
                .body(request.toString())
                .post("/v5/participants/{participantContextId}/transferprocesses", VANILLA_CONSUMER.getParticipantContextId())
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().jsonPath().getString("@id");
    }

    /**
     * An offer whose policy permits the use with no constraint: the Management API v5 of the vanilla control plane
     * rejects contract requests on a policy with no rule.
     */
    private String createOffer(MdsParticipant provider, String baseUrl) {
        var assetId = UUID.randomUUID().toString();
        provider.createAsset(assetId, Map.of(), Map.of(
                EDC_NAMESPACE + "type", "HttpData",
                EDC_NAMESPACE + "baseUrl", baseUrl
        ));
        var policyId = provider.createPolicyDefinition(policy(List.of(createObjectBuilder().add("action", "use").build())));
        provider.createContractDefinition(assetId, UUID.randomUUID().toString(), policyId, policyId);
        return assetId;
    }

}
