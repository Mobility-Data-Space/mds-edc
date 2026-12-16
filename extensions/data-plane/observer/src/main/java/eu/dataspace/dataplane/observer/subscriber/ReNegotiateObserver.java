package eu.dataspace.dataplane.observer.subscriber;

import eu.dataspace.dataplane.observer.ObserverConfig;
import eu.dataspace.dataplane.observer.ObserverControlPlane;
import org.eclipse.edc.connector.controlplane.transfer.spi.event.TransferProcessTerminated;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.event.Event;
import org.eclipse.edc.spi.event.EventEnvelope;
import org.eclipse.edc.spi.event.EventSubscriber;

public class ReNegotiateObserver implements EventSubscriber {
    private final ObserverConfig configuration;
    private final ParticipantContext participantContext;
    private final ObserverControlPlane controlPlane;

    public ReNegotiateObserver(ObserverConfig configuration, ParticipantContext participantContext,
                               ObserverControlPlane controlPlane) {
        this.configuration = configuration;
        this.participantContext = participantContext;
        this.controlPlane = controlPlane;
    }

    @Override
    public <E extends Event> void on(EventEnvelope<E> event) {
        if (event.getPayload() instanceof TransferProcessTerminated terminated && isObserverTransfer(terminated)) {
            controlPlane.negotiateObserverOffer(configuration, participantContext);
        }
    }

    private boolean isObserverTransfer(TransferProcessTerminated terminated) {
        return controlPlane.isConsumerTransferOnAsset(terminated.getTransferProcessId(), configuration.datasetId());
    }
}
