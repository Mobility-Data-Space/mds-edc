package eu.dataspace.connector.tests;

import io.restassured.response.ValidatableResponse;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.AssetDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.AtomicConstraintDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.ContractNegotiationDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.DatasetRequestDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PermissionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDefinitionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.RejectNegotiationDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.TransferProcessDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.WithContext;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;

/**
 * A vanilla EDC control plane, through its Management API v5.
 */
record VanillaConnector(VanillaControlPlane controlPlane) implements Connector {

    @Override
    public Participant counterParty() {
        return controlPlane.asCounterParty();
    }

    @Override
    public void storeSecret(String key, String value) {
        controlPlane.storeSecret(key, value);
    }

    /**
     * The source data address is the asset {@code dataplaneMetadata}, that the control plane passes to its data plane.
     */
    @Override
    public String createOffer(Map<String, Object> dataAddressProperties, List<Constraint> contractConstraints) {
        var asset = new AssetDto(UUID.randomUUID().toString(), Map.of(), Map.of(), Map.of(
                "@type", "DataplaneMetadata",
                "properties", dataAddressProperties
        ));
        var accessPolicy = new PolicyDefinitionDto(new PolicyDto(List.of(new PermissionDto())));
        var constraints = contractConstraints.stream()
                .map(it -> new AtomicConstraintDto(it.leftOperand(), it.operator(), it.rightOperand()))
                .toList();
        var contractPolicy = new PolicyDefinitionDto(new PolicyDto(List.of(new PermissionDto("use", constraints))));
        return controlPlane.client().setupResources(controlPlane.getParticipantContextId(), asset, accessPolicy, contractPolicy);
    }

    @Override
    public String getDataset(Connector provider, String assetId) {
        var context = controlPlane.getParticipantContextId();
        var request = new DatasetRequestDto(assetId, DEFAULT_PROFILE_ID, provider.counterParty().getProtocolUrl(), provider.counterParty().getId());
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .body(new WithContext<>(request))
                .post("/v5/participants/{participantContextId}/catalog/dataset/request", context)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().body().asString();
    }

    @Override
    public String initiateNegotiation(Connector provider, String assetId) {
        var client = controlPlane.client();
        var context = controlPlane.getParticipantContextId();
        var providerAddress = provider.counterParty().getProtocolUrl();
        var providerId = provider.counterParty().getId();

        var dataset = client.fetchDataset(context, DEFAULT_PROFILE_ID, assetId, providerAddress, providerId);
        assertThat(dataset.offers()).isNotEmpty();

        return client.initContractNegotiation(context, DEFAULT_PROFILE_ID, assetId,
                dataset.offers().getFirst(), providerAddress, providerId);
    }

    @Override
    public String negotiate(Connector provider, String assetId) {
        var negotiationId = initiateNegotiation(provider, assetId);
        controlPlane.client().waitForContractNegotiationState(controlPlane.getParticipantContextId(), negotiationId, FINALIZED.name());
        return getNegotiation(negotiationId).getContractAgreementId();
    }

    @Override
    public String getNegotiationState(String negotiationId) {
        return controlPlane.client().negotiations().getState(controlPlane.getParticipantContextId(), negotiationId);
    }

    @Override
    public boolean isNegotiationPending(String negotiationId) {
        return getNegotiation(negotiationId).isPending();
    }

    @Override
    public String correlatedNegotiationId(String counterPartyNegotiationId) {
        return assertThat(queryByCorrelationId("contractnegotiations", counterPartyNegotiationId, ContractNegotiationDto[].class))
                .singleElement().actual().getId();
    }

    @Override
    public ValidatableResponse approveNegotiation(String negotiationId) {
        var context = controlPlane.getParticipantContextId();
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .post("/v5/participants/{participantContextId}/contractnegotiations/{id}/approve", context, negotiationId)
                .then()
                .log().ifValidationFails();
    }

    @Override
    public ValidatableResponse rejectNegotiation(String negotiationId) {
        var context = controlPlane.getParticipantContextId();
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .body(new WithContext<>(new RejectNegotiationDto()))
                .post("/v5/participants/{participantContextId}/contractnegotiations/{id}/reject", context, negotiationId)
                .then()
                .log().ifValidationFails();
    }

    @Override
    public JsonObject waitForEvent(String eventType) {
        return controlPlane.waitForEvent(eventType);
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
    public String correlatedTransferId(String counterPartyTransferProcessId) {
        return assertThat(queryByCorrelationId("transferprocesses", counterPartyTransferProcessId, TransferProcessDto[].class))
                .singleElement().actual().getId();
    }

    @Override
    public void terminateTransfer(String transferProcessId) {
        controlPlane.client().transfers().terminateTransfer(controlPlane.getParticipantContextId(), transferProcessId, "terminated by the test");
    }

    /**
     * The upstream client has no contract agreement API, nor the contract id of the transfer process.
     */
    @Override
    public String getTransferAgreementId(String transferProcessId) {
        var context = controlPlane.getParticipantContextId();
        return controlPlane.client().baseManagementRequest(context)
                .get("/v5/participants/{participantContextId}/transferprocesses/{id}", context, transferProcessId)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().jsonPath().getString("contractId");
    }

    @Override
    public JsonObject getAgreement(String agreementId) {
        var context = controlPlane.getParticipantContextId();
        return controlPlane.client().baseManagementRequest(context)
                .get("/v5/participants/{participantContextId}/contractagreements/{id}", context, agreementId)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().body().as(JsonObject.class);
    }

    @Override
    public ValidatableResponse retireAgreement(String agreementId, String reason) {
        var context = controlPlane.getParticipantContextId();
        var body = createObjectBuilder()
                .add("@context", createArrayBuilder().add("https://w3id.org/edc/connector/management/v2"))
                .add("@type", "RetireAgreement")
                .add("reason", reason)
                .build();
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .body(body.toString())
                .post("/v5/participants/{participantContextId}/contractagreements/{id}/retire", context, agreementId)
                .then()
                .log().ifValidationFails();
    }

    @Override
    public ValidatableResponse unretireAgreement(String agreementId) {
        var context = controlPlane.getParticipantContextId();
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .post("/v5/participants/{participantContextId}/contractagreements/{id}/unretire", context, agreementId)
                .then()
                .log().ifValidationFails();
    }

    private ContractNegotiationDto getNegotiation(String negotiationId) {
        return controlPlane.client().negotiations().getNegotiation(controlPlane.getParticipantContextId(), negotiationId);
    }

    /**
     * Queries the processes (negotiations or transfers) correlated to the counter party one. The query is not the
     * upstream {@code QuerySpectDto}: Jackson does not serialize its {@code filterExpression}, so it would match all.
     */
    private <T> T queryByCorrelationId(String processes, String counterPartyProcessId, Class<T> type) {
        var context = controlPlane.getParticipantContextId();
        var query = createObjectBuilder()
                .add("@context", createArrayBuilder().add("https://w3id.org/edc/connector/management/v2"))
                .add("@type", "QuerySpec")
                .add("filterExpression", createArrayBuilder().add(createObjectBuilder()
                        .add("@type", "Criterion")
                        .add("operandLeft", "correlationId")
                        .add("operator", "=")
                        .add("operandRight", counterPartyProcessId)))
                .build();
        return controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .body(query.toString())
                .post("/v5/participants/{participantContextId}/{processes}/request", context, processes)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().as(type);
    }

    @Override
    public String toString() {
        return "vanilla";
    }
}
