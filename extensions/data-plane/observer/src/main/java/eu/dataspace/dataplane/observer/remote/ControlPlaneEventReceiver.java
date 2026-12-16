package eu.dataspace.dataplane.observer.remote;

import org.eclipse.edc.connector.controlplane.contract.spi.event.contractagreement.ContractAgreementRetired;
import org.eclipse.edc.connector.controlplane.contract.spi.event.contractnegotiation.ContractNegotiationFinalized;
import org.eclipse.edc.connector.controlplane.transfer.spi.event.TransferProcessStarted;
import org.eclipse.edc.connector.controlplane.transfer.spi.event.TransferProcessTerminated;
import org.eclipse.edc.participantcontext.spi.types.ParticipantEvent;
import org.eclipse.edc.spi.event.Event;
import org.eclipse.edc.spi.event.EventRouter;
import org.eclipse.edc.spi.result.Result;
import org.jetbrains.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Receives the control plane events, as sent by its callbacks ({@code edc.callback.<id>.*}), and publishes them on the
 * local {@link EventRouter}, where the observer subscribers listen as they would in the control plane runtime. The
 * synchronous subscribers run before the callback responds, so a callback fails when the event cannot be stored.
 * <p>
 * With a participant context id, as for a multi-participant control plane, the events of the other participant
 * contexts are ignored.
 */
public class ControlPlaneEventReceiver {

    /**
     * The control plane events the observer listens to, by the type name of their callback envelope.
     */
    static final Map<String, Class<? extends Event>> EVENT_TYPES = Stream.of(
            ContractNegotiationFinalized.class,
            TransferProcessStarted.class,
            TransferProcessTerminated.class,
            ContractAgreementRetired.class
    ).collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final ObjectMapper mapper;
    private final EventRouter eventRouter;
    private final @Nullable String participantContextId;

    /**
     * @param participantContextId the participant context whose events are published, null to publish all of them
     */
    public ControlPlaneEventReceiver(ObjectMapper mapper, EventRouter eventRouter, @Nullable String participantContextId) {
        this.mapper = mapper;
        this.eventRouter = eventRouter;
        this.participantContextId = participantContextId;
    }

    /**
     * Publishes the event of the callback envelope, ignoring the events the observer doesn't listen to and those of
     * other participant contexts.
     *
     * @return failure if the envelope cannot be read.
     */
    public Result<Void> receive(String envelope) {
        Event event;
        try {
            var tree = mapper.readTree(envelope);
            var type = tree.path("type").asString(null);
            var payload = tree.get("payload");
            if (type == null || payload == null) {
                return Result.failure("Not an event envelope: 'type' and 'payload' are required");
            }

            var eventClass = EVENT_TYPES.get(type);
            if (eventClass == null) {
                return Result.success();
            }

            event = mapper.treeToValue(payload, eventClass);
        } catch (Exception e) {
            return Result.failure("Cannot read the event envelope: " + e.getMessage());
        }

        if (isOfParticipantContext(event)) {
            eventRouter.publish(event);
        }
        return Result.success();
    }

    private boolean isOfParticipantContext(Event event) {
        return participantContextId == null
                || !(event instanceof ParticipantEvent participantEvent)
                || Objects.equals(participantContextId, participantEvent.getParticipantContextId());
    }
}
