package eu.dataspace.dataplane.observer;

import org.eclipse.edc.connector.controlplane.contract.spi.types.agreement.ContractAgreement;
import org.eclipse.edc.connector.controlplane.services.spi.contractagreement.ContractAgreementService;
import org.eclipse.edc.connector.controlplane.services.spi.transferprocess.TransferProcessService;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcess;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferRequest;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.spi.result.ServiceResult;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalObserverControlPlaneTest {

    private final TransferProcessService transferProcessService = mock();
    private final ContractAgreementService agreementService = mock();
    private final LocalObserverControlPlane controlPlane = new LocalObserverControlPlane(mock(), transferProcessService, agreementService);
    private final ObserverConfig config = new ObserverConfig("observer-id", "http://observer-url", "dataset-id",
            "dataspace-protocol-http:2025-1", "HttpData-PULL", Duration.ofSeconds(30));
    private final ParticipantContext participantContext = ParticipantContext.Builder.newInstance()
            .participantContextId("participant-context-id")
            .identity("participant-identity")
            .build();

    @Nested
    class InitiateObserverTransfer {

        @Test
        void shouldInitiateTransferOnAgreement() {
            when(transferProcessService.initiateTransfer(any(), any())).thenReturn(ServiceResult.success(mock()));

            var result = controlPlane.initiateObserverTransfer(config, participantContext, "agreement-id");

            assertThat(result).isSucceeded();
            var captor = ArgumentCaptor.forClass(TransferRequest.class);
            verify(transferProcessService).initiateTransfer(eq(participantContext), captor.capture());
            var request = captor.getValue();
            assertThat(request.getContractId()).isEqualTo("agreement-id");
            assertThat(request.getCounterPartyAddress()).isEqualTo("http://observer-url");
            assertThat(request.getProfile()).isEqualTo("dataspace-protocol-http:2025-1");
            assertThat(request.getTransferType()).isEqualTo("HttpData-PULL");
        }

        @Test
        void shouldFail_whenTransferCannotBeInitiated() {
            when(transferProcessService.initiateTransfer(any(), any())).thenReturn(ServiceResult.badRequest("error"));

            var result = controlPlane.initiateObserverTransfer(config, participantContext, "agreement-id");

            assertThat(result).isFailed();
        }
    }

    @Nested
    class AgreementProviderId {

        @Test
        void shouldReturnProvider() {
            when(agreementService.findById("agreement-id")).thenReturn(ContractAgreement.Builder.newInstance()
                    .id("agreement-id").providerId("observer-id").consumerId("consumer-id").assetId("dataset-id")
                    .policy(Policy.Builder.newInstance().build()).build());

            assertThat(controlPlane.agreementProviderId("agreement-id")).isEqualTo("observer-id");
        }

        @Test
        void shouldReturnNull_whenAgreementDoesNotExist() {
            assertThat(controlPlane.agreementProviderId("agreement-id")).isNull();
        }
    }

    @Nested
    class IsConsumerTransferOnAsset {

        @Test
        void shouldReturnTrue_whenConsumerTransferOnAsset() {
            when(transferProcessService.findById("transfer-id")).thenReturn(transferProcess(TransferProcess.Type.CONSUMER, "dataset-id"));

            assertThat(controlPlane.isConsumerTransferOnAsset("transfer-id", "dataset-id")).isTrue();
        }

        @Test
        void shouldReturnFalse_whenProviderTransfer() {
            when(transferProcessService.findById("transfer-id")).thenReturn(transferProcess(TransferProcess.Type.PROVIDER, "dataset-id"));

            assertThat(controlPlane.isConsumerTransferOnAsset("transfer-id", "dataset-id")).isFalse();
        }

        @Test
        void shouldReturnFalse_whenAnotherAsset() {
            when(transferProcessService.findById("transfer-id")).thenReturn(transferProcess(TransferProcess.Type.CONSUMER, "another-asset"));

            assertThat(controlPlane.isConsumerTransferOnAsset("transfer-id", "dataset-id")).isFalse();
        }

        @Test
        void shouldReturnFalse_whenTransferDoesNotExist() {
            assertThat(controlPlane.isConsumerTransferOnAsset("transfer-id", "dataset-id")).isFalse();
        }

        private TransferProcess transferProcess(TransferProcess.Type type, String assetId) {
            return TransferProcess.Builder.newInstance().id("transfer-id").type(type).assetId(assetId).build();
        }
    }
}
