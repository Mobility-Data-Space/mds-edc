package eu.dataspace.dataplane.observer.subscriber;

import eu.dataspace.dataplane.observer.ObserverConfig;
import org.eclipse.edc.connector.controlplane.contract.spi.event.contractnegotiation.ContractNegotiationFinalized;
import eu.dataspace.dataplane.observer.ObserverControlPlane;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.event.Event;
import org.eclipse.edc.spi.event.EventEnvelope;
import org.eclipse.edc.spi.event.EventSubscriber;
import org.eclipse.edc.spi.monitor.Monitor;

/**
 * Listens for {@link org.eclipse.edc.connector.controlplane.contract.spi.event.contractnegotiation.ContractNegotiationFinalized}
 * events and, when the finalized negotiation is identified as belonging to the configured DFRS observer
 * (matching both the observer participant ID and dataset ID), initiates a transfer process toward the observer.
 */
public class StartObserverTransfer implements EventSubscriber {
    private final ObserverConfig configuration;
    private final ParticipantContext participantContext;
    private final ObserverControlPlane controlPlane;
    private final Monitor monitor;

    public StartObserverTransfer(ObserverConfig configuration, ParticipantContext participantContext,
                                 ObserverControlPlane controlPlane, Monitor monitor) {
        this.configuration = configuration;
        this.participantContext = participantContext;
        this.controlPlane = controlPlane;
        this.monitor = monitor;
    }

    @Override
    public <E extends Event> void on(EventEnvelope<E> event) {
        if (event.getPayload() instanceof ContractNegotiationFinalized finalized && isObserverNegotiation(finalized)) {
            controlPlane.initiateObserverTransfer(configuration, participantContext, finalized.getContractAgreement().getId())
                    .onFailure(failure -> monitor.severe("Cannot Initiate DFRS Observer transfer: " + failure.getFailureDetail()));
        }
    }

    private boolean isObserverNegotiation(ContractNegotiationFinalized finalized) {
        return finalized.getCounterPartyId().equals(configuration.id()) && finalized.getContractAgreement().getAssetId().equals(configuration.datasetId());
    }
}
