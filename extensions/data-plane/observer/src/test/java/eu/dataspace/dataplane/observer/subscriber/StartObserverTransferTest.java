package eu.dataspace.dataplane.observer.subscriber;

import eu.dataspace.dataplane.observer.ObserverConfig;
import eu.dataspace.dataplane.observer.ObserverControlPlane;
import org.eclipse.edc.connector.controlplane.contract.spi.event.contractnegotiation.ContractNegotiationFinalized;
import org.eclipse.edc.connector.controlplane.contract.spi.types.agreement.ContractAgreement;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.spi.event.Event;
import org.eclipse.edc.spi.event.EventEnvelope;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StartObserverTransferTest {

    private final ObserverControlPlane controlPlane = mock();
    private final Monitor monitor = mock();
    private final String observerParticipantId = "provider-id";
    private final ObserverConfig config = new ObserverConfig(
            observerParticipantId, "http://provider-url", "dataset-id",
            "dataspace-protocol-http:2025-1", "HttpData-PULL", Duration.ofSeconds(30));
    private final ParticipantContext participantContext = ParticipantContext.Builder.newInstance()
            .participantContextId("consumer-participant-id")
            .identity("consumer-identity")
            .build();

    private final StartObserverTransfer subscriber = new StartObserverTransfer(
            config, participantContext, controlPlane, monitor);

    @Test
    void shouldDoNothing_whenEventIsNotContractNegotiationFinalized() {
        var event = mock(Event.class);

        subscriber.on(envelope(event));

        verifyNoInteractions(controlPlane, monitor);
    }

    @Test
    void shouldDoNothing_whenCounterPartyNotObserver() {
        var agreement = contractAgreement("agreement-1");
        var event = ContractNegotiationFinalized.Builder.newInstance()
                .contractNegotiationId("neg-1")
                .counterPartyId("another-participant")
                .counterPartyAddress("http://provider-url")
                .protocol("dataspace-protocol-http:2025-1")
                .contractAgreement(agreement)
                .build();

        subscriber.on(envelope(event));

        verifyNoInteractions(controlPlane);
    }

    @Test
    void shouldInitiateTransfer_whenContractNegotiationFinalizedReceivedOnObserverProvider() {
        when(controlPlane.initiateObserverTransfer(any(), any(), any())).thenReturn(Result.success());
        var agreement = contractAgreement("agreement-1");
        var event = ContractNegotiationFinalized.Builder.newInstance()
                .contractNegotiationId("neg-1")
                .counterPartyId(observerParticipantId)
                .counterPartyAddress("http://provider-url")
                .protocol("dataspace-protocol-http:2025-1")
                .contractAgreement(agreement)
                .build();

        subscriber.on(envelope(event));

        verify(controlPlane).initiateObserverTransfer(config, participantContext, "agreement-1");
    }

    @Test
    void shouldLogSevere_whenInitiateTransferFails() {
        when(controlPlane.initiateObserverTransfer(any(), any(), any()))
                .thenReturn(Result.failure("transfer error"));
        var event = ContractNegotiationFinalized.Builder.newInstance()
                .contractNegotiationId("neg-1")
                .counterPartyId(observerParticipantId)
                .counterPartyAddress("http://provider-url")
                .protocol("dataspace-protocol-http:2025-1")
                .contractAgreement(contractAgreement("agreement-1"))
                .build();

        subscriber.on(envelope(event));

        verify(monitor).severe(any(String.class));
    }

    private ContractAgreement contractAgreement(String id) {
        return ContractAgreement.Builder.newInstance()
                .id(id)
                .providerId("provider-id")
                .consumerId("consumer-id")
                .assetId("dataset-id")
                .policy(Policy.Builder.newInstance().build())
                .build();
    }

    private <T extends Event> EventEnvelope<ContractNegotiationFinalized> envelope(T event) {
        return EventEnvelope.Builder.newInstance()
                .at(1)
                .payload(event)
                .build();
    }
}
