package eu.dataspace.connector.tests;

import io.restassured.response.ValidatableResponse;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.ID;

/**
 * An MDS connector, through its Management API v4.
 */
record MdsConnector(MdsParticipant participant) implements Connector {

    @Override
    public Participant counterParty() {
        return participant;
    }

    @Override
    public void storeSecret(String key, String value) {
        participant.storeSecret(key, value);
    }

    @Override
    public String createOffer(Map<String, Object> dataAddressProperties, List<Constraint> contractConstraints) {
        var assetId = UUID.randomUUID().toString();
        participant.createAsset(assetId, Map.of(), dataAddressProperties);
        var accessPolicyId = participant.createPolicyDefinition(policy(List.of(createObjectBuilder().add("action", "use").build())));
        var constraints = createArrayBuilder();
        contractConstraints.forEach(it -> constraints.add(it.toJson("Constraint")));
        var contractPolicyId = contractConstraints.isEmpty() ? accessPolicyId : participant.createPolicyDefinition(
                policy(List.of(createObjectBuilder().add("action", "use").add("constraint", constraints).build()), MDS_POLICY_CONTEXT));
        participant.createContractDefinition(assetId, UUID.randomUUID().toString(), accessPolicyId, contractPolicyId);
        return assetId;
    }

    /**
     * An ODRL set of the permissions, in the terms of the management context: the ODRL context bundled in EDC 1.0.0
     * ({@code http://www.w3.org/ns/odrl.jsonld}) maps the {@code neq} operator to {@code odrl:neg}.
     */
    private static JsonObject policy(List<JsonObject> permissions) {
        return createObjectBuilder()
                .add("@type", "Set")
                .add("permission", createArrayBuilder(permissions))
                .build();
    }

    private static JsonObject policy(List<JsonObject> permissions, String context) {
        return createObjectBuilder()
                .add("@context", context)
                .add("@type", "Set")
                .add("permission", createArrayBuilder(permissions))
                .build();
    }

    @Override
    public String getDataset(Connector provider, String assetId) {
        return participant.getCatalogDatasets(provider.counterParty()).stream()
                .map(JsonValue::asJsonObject)
                .filter(dataset -> assetId.equals(dataset.getString(ID)))
                .findFirst()
                .orElseThrow()
                .toString();
    }

    @Override
    public String initiateNegotiation(Connector provider, String assetId) {
        return participant.initContractNegotiation(provider.counterParty(), assetId);
    }

    @Override
    public String negotiate(Connector provider, String assetId) {
        var negotiationId = initiateNegotiation(provider, assetId);
        await().untilAsserted(() -> assertThat(participant.getContractNegotiationState(negotiationId)).isEqualTo(FINALIZED.name()));
        return participant.getContractNegotiation(negotiationId).getString("contractAgreementId");
    }

    @Override
    public String getNegotiationState(String negotiationId) {
        return participant.getContractNegotiationState(negotiationId);
    }

    @Override
    public boolean isNegotiationPending(String negotiationId) {
        return participant.getPendingNegotiation(negotiationId) != null;
    }

    @Override
    public String correlatedNegotiationId(String counterPartyNegotiationId) {
        return assertThat(participant.getContractNegotiationsCorrelatedTo(counterPartyNegotiationId))
                .singleElement().actual().asJsonObject().getString(ID);
    }

    @Override
    public ValidatableResponse approveNegotiation(String negotiationId) {
        return participant.approveNegotiation(negotiationId);
    }

    @Override
    public ValidatableResponse rejectNegotiation(String negotiationId) {
        return participant.rejectNegotiation(negotiationId);
    }

    @Override
    public JsonObject waitForEvent(String eventType) {
        return participant.waitForEvent(eventType);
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
    public String correlatedTransferId(String counterPartyTransferProcessId) {
        return participant.getTransferProcesses().stream()
                .map(JsonValue::asJsonObject)
                .filter(transfer -> counterPartyTransferProcessId.equals(transfer.getString("correlationId", null)))
                .map(transfer -> transfer.getString("@id"))
                .findFirst()
                .orElseThrow();
    }

    @Override
    public void terminateTransfer(String transferProcessId) {
        participant.terminateTransfer(transferProcessId);
    }

    @Override
    public String toString() {
        return "MDS";
    }

    @Override
    public String getTransferAgreementId(String transferProcessId) {
        return participant.getTransferProcess(transferProcessId).getString("contractId");
    }

    @Override
    public JsonObject getAgreement(String agreementId) {
        return participant.getContractAgreement(agreementId);
    }

    @Override
    public ValidatableResponse retireAgreement(String agreementId, String reason) {
        return participant.retireAgreement(agreementId, reason);
    }

    @Override
    public ValidatableResponse unretireAgreement(String agreementId) {
        return participant.unretireAgreement(agreementId);
    }
}
