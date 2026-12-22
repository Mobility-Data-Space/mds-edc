package eu.dataspace.connector.tests;

import jakarta.json.JsonArray;
import jakarta.json.JsonValue;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.policy;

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
    public String createOffer(Map<String, Object> dataAddressProperties) {
        var assetId = UUID.randomUUID().toString();
        participant.createAsset(assetId, Map.of(), dataAddressProperties);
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
                .filter(transfer -> counterPartyTransferProcessId.equals(transfer.getString("correlationId")))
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
}
