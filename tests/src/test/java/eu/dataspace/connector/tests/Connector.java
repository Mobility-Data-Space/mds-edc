package eu.dataspace.connector.tests;

import io.restassured.response.ValidatableResponse;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;

import java.util.List;
import java.util.Map;

/**
 * What the shared scenarios do with a connector, whatever it is: an MDS connector ({@link MdsConnector}, Management API
 * v4) or a vanilla EDC control plane ({@link VanillaConnector}, Management API v5). This way a scenario runs with any
 * combination of them as provider and consumer.
 */
public interface Connector {

    static Connector of(MdsParticipant participant) {
        return new MdsConnector(participant);
    }

    static Connector of(VanillaControlPlane controlPlane) {
        return new VanillaConnector(controlPlane);
    }

    /**
     * The connector as counter party of the DSP requests: its id and DSP endpoint.
     */
    Participant counterParty();

    /**
     * Stores a secret where the connector's data plane reads it (e.g. the ones referenced by a data address).
     */
    void storeSecret(String key, String value);

    /**
     * Offers an asset with the data address properties, with a policy that permits the use with no constraint: the
     * Management API v5 rejects contract requests on a policy with no rule.
     */
    default String createOffer(Map<String, Object> dataAddressProperties) {
        return createOffer(dataAddressProperties, List.of());
    }

    /**
     * Offers an asset with the data address properties: the access policy permits the use with no constraint, the
     * contract policy permits it under the constraints.
     */
    String createOffer(Map<String, Object> dataAddressProperties, List<Constraint> contractConstraints);

    /**
     * The dataset of the asset in the provider catalog, as JSON.
     */
    String getDataset(Connector provider, String assetId);

    /**
     * Requests a contract on the first offer of the provider asset, returning the negotiation id.
     */
    String initiateNegotiation(Connector provider, String assetId);

    /**
     * Negotiates a contract on the provider asset, returning the local id of the agreement: in EDC 1.0 each side has its
     * own, the shared one is {@code agreementId}.
     */
    String negotiate(Connector provider, String assetId);

    String getNegotiationState(String negotiationId);

    /**
     * Whether the negotiation waits for a manual approval or rejection.
     */
    boolean isNegotiationPending(String negotiationId);

    /**
     * The id of the contract negotiation of this connector that is correlated (DSP process id) to the counter party
     * one, e.g. the provider negotiation of a consumer one.
     */
    String correlatedNegotiationId(String counterPartyNegotiationId);

    ValidatableResponse approveNegotiation(String negotiationId);

    ValidatableResponse rejectNegotiation(String negotiationId);

    /**
     * Waits for a contract event of the connector, discarding the ones of other types received before it. The events
     * received by a test are discarded at its end.
     */
    JsonObject waitForEvent(String eventType);

    /**
     * Starts a transfer: the destination properties, if any, are passed to the data planes as {@code dataplaneMetadata}
     * properties. The callbacks are in the compact form, accepted by both the Management API versions.
     */
    String startTransfer(Connector provider, String agreementId, String transferType, Map<String, Object> destination, JsonArray callbacks);

    /**
     * Negotiates a contract on the provider asset and starts a transfer on it.
     */
    default String requestAsset(Connector provider, String assetId, String transferType, Map<String, Object> destination, JsonArray callbacks) {
        return startTransfer(provider, negotiate(provider, assetId), transferType, destination, callbacks);
    }

    void awaitTransfer(String transferProcessId, TransferProcessStates state);

    /**
     * The id of the transfer process of this connector that is correlated (DSP process id) to the counter party one,
     * e.g. the provider transfer process of a consumer one.
     */
    String correlatedTransferId(String counterPartyTransferProcessId);

    void terminateTransfer(String transferProcessId);

    /**
     * The local id of the contract agreement of the transfer process.
     */
    String getTransferAgreementId(String transferProcessId);

    /**
     * The contract agreement, with its retirement properties ({@code retired}, {@code retirementReason}).
     */
    JsonObject getAgreement(String agreementId);

    ValidatableResponse retireAgreement(String agreementId, String reason);

    ValidatableResponse unretireAgreement(String agreementId);

    /**
     * An ODRL atomic constraint, e.g. {@code (MDS ManualApproval, eq, true)}.
     */
    record Constraint(String leftOperand, String operator, String rightOperand) {
    }
}
