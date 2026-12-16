package eu.dataspace.dataplane.observer;

import org.eclipse.edc.connector.controlplane.services.spi.contractagreement.ContractAgreementService;
import org.eclipse.edc.connector.controlplane.services.spi.transferprocess.TransferProcessService;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcess;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferRequest;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.result.Result;
import org.jetbrains.annotations.Nullable;

/**
 * The control plane in the same runtime, as for the embedded data plane: calls its services directly.
 */
public class LocalObserverControlPlane implements ObserverControlPlane {

    private final ObserverNegotiationService negotiationService;
    private final TransferProcessService transferProcessService;
    private final ContractAgreementService agreementService;

    public LocalObserverControlPlane(ObserverNegotiationService negotiationService, TransferProcessService transferProcessService,
                                     ContractAgreementService agreementService) {
        this.negotiationService = negotiationService;
        this.transferProcessService = transferProcessService;
        this.agreementService = agreementService;
    }

    @Override
    public boolean hasObserverAgreement(ObserverConfig configuration) {
        return negotiationService.isNegotiationAlreadySetup(configuration);
    }

    @Override
    public void negotiateObserverOffer(ObserverConfig configuration, ParticipantContext participantContext) {
        negotiationService.negotiateObserverOffer(configuration, participantContext);
    }

    @Override
    public Result<Void> initiateObserverTransfer(ObserverConfig configuration, ParticipantContext participantContext, String contractAgreementId) {
        var transferRequest = TransferRequest.Builder.newInstance()
                .profile(configuration.profile())
                .counterPartyAddress(configuration.url())
                .contractId(contractAgreementId)
                .transferType(configuration.transferProfile())
                .build();

        var result = transferProcessService.initiateTransfer(participantContext, transferRequest);
        return result.succeeded() ? Result.success() : Result.failure(result.getFailureDetail());
    }

    @Override
    public @Nullable String agreementProviderId(String contractAgreementId) {
        var agreement = agreementService.findById(contractAgreementId);
        return agreement == null ? null : agreement.getProviderId();
    }

    @Override
    public boolean isConsumerTransferOnAsset(String transferProcessId, String assetId) {
        var transferProcess = transferProcessService.findById(transferProcessId);
        return transferProcess != null
                && transferProcess.getType() == TransferProcess.Type.CONSUMER
                && assetId.equals(transferProcess.getAssetId());
    }
}
