package eu.dataspace.dataplane.observer;

import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.result.Result;
import org.jetbrains.annotations.Nullable;

/**
 * What the observer needs from the control plane: the observer runs in the data plane, that reaches the control plane
 * either in the same runtime ({@link LocalObserverControlPlane}, embedded data plane) or through its management API
 * ({@link eu.dataspace.dataplane.observer.remote.ManagementApiObserverControlPlane}, standalone data plane).
 */
public interface ObserverControlPlane {

    /**
     * Whether a negotiation with the observer on its dataset is already finalized.
     *
     * @throws org.eclipse.edc.spi.EdcException if the negotiations cannot be searched.
     */
    boolean hasObserverAgreement(ObserverConfig configuration);

    /**
     * Requests the observer dataset and starts the negotiation on its first offer. Asynchronous: failures are logged.
     */
    void negotiateObserverOffer(ObserverConfig configuration, ParticipantContext participantContext);

    /**
     * Starts the transfer towards the observer on the agreement.
     */
    Result<Void> initiateObserverTransfer(ObserverConfig configuration, ParticipantContext participantContext, String contractAgreementId);

    /**
     * The provider of the agreement, null if the agreement doesn't exist.
     */
    @Nullable
    String agreementProviderId(String contractAgreementId);

    /**
     * Whether the transfer process exists, is a consumer one and is on the asset.
     */
    boolean isConsumerTransferOnAsset(String transferProcessId, String assetId);
}
