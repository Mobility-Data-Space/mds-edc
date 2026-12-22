package eu.dataspace.connector.tests;

import jakarta.json.JsonArray;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;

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
    String createOffer(Map<String, Object> dataAddressProperties);

    /**
     * Negotiates a contract on the provider asset, returning the local id of the agreement: in EDC 1.0 each side has its
     * own, the shared one is {@code agreementId}.
     */
    String negotiate(Connector provider, String assetId);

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
}
