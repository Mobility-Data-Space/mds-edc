package eu.dataspace.connector.tests;

import jakarta.json.JsonArray;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.AssetDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PermissionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDefinitionDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.PolicyDto;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.TransferProcessDto;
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
    public String createOffer(Map<String, Object> dataAddressProperties) {
        var asset = new AssetDto(UUID.randomUUID().toString(), Map.of(), Map.of(), Map.of(
                "@type", "DataplaneMetadata",
                "properties", dataAddressProperties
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
        var context = controlPlane.getParticipantContextId();
        var query = createObjectBuilder()
                .add("@context", createArrayBuilder().add("https://w3id.org/edc/connector/management/v2"))
                .add("@type", "QuerySpec")
                .add("filterExpression", createArrayBuilder().add(createObjectBuilder()
                        .add("@type", "Criterion")
                        .add("operandLeft", "correlationId")
                        .add("operator", "=")
                        .add("operandRight", counterPartyTransferProcessId)))
                .build();
        var transferProcesses = controlPlane.client().baseManagementRequest(context)
                .contentType(JSON)
                .body(query.toString())
                .post("/v5/participants/{participantContextId}/transferprocesses/request", context)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().as(TransferProcessDto[].class);

        return assertThat(transferProcesses).singleElement().actual().getId();
    }

    @Override
    public void terminateTransfer(String transferProcessId) {
        controlPlane.client().transfers().terminateTransfer(controlPlane.getParticipantContextId(), transferProcessId, "terminated by the test");
    }

    @Override
    public String toString() {
        return "vanilla";
    }
}
