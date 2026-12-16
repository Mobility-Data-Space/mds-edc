package eu.dataspace.dataplane.observer.remote;

import org.eclipse.edc.connector.controlplane.contract.spi.event.contractagreement.ContractAgreementRetired;
import org.eclipse.edc.connector.controlplane.contract.spi.event.contractnegotiation.ContractNegotiationFinalized;
import org.eclipse.edc.connector.controlplane.contract.spi.types.agreement.ContractAgreement;
import org.eclipse.edc.connector.controlplane.transfer.spi.event.TransferProcessStarted;
import org.eclipse.edc.connector.controlplane.transfer.spi.event.TransferProcessTerminated;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.policy.model.Action;
import org.eclipse.edc.policy.model.AtomicConstraint;
import org.eclipse.edc.policy.model.LiteralExpression;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.policy.model.PolicyRegistrationTypes;
import org.eclipse.edc.spi.event.Event;
import org.eclipse.edc.spi.event.EventEnvelope;
import org.eclipse.edc.spi.event.EventRouter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ControlPlaneEventReceiverTest {

    private final JacksonTypeManager typeManager = typeManager();
    private final EventRouter eventRouter = mock();
    private final ControlPlaneEventReceiver receiver = new ControlPlaneEventReceiver(typeManager.getMapper(), eventRouter, null);

    @Test
    void shouldPublishTransferProcessStarted_withItsDataAddress() {
        var event = TransferProcessStarted.Builder.newInstance()
                .transferProcessId("transfer-id")
                .assetId("asset-id")
                .contractId("contract-id")
                .type("CONSUMER")
                .protocol("dataspace-protocol-http:2025-1")
                .participantContextId("participant-context-id")
                .dataAddress(DataAddress.Builder.newInstance().type("HttpData")
                        .property("endpoint", "http://observer/public")
                        .property("authorization", "token")
                        .build())
                .build();

        var result = receiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        var published = (TransferProcessStarted) published();
        assertThat(published.getTransferProcessId()).isEqualTo("transfer-id");
        assertThat(published.getAssetId()).isEqualTo("asset-id");
        assertThat(published.getContractId()).isEqualTo("contract-id");
        assertThat(published.getType()).isEqualTo("CONSUMER");
        assertThat(published.getDataAddress().getStringProperty("endpoint")).isEqualTo("http://observer/public");
        assertThat(published.getDataAddress().getStringProperty("authorization")).isEqualTo("token");
    }

    @Test
    void shouldPublishContractNegotiationFinalized_withItsAgreementPolicy() {
        var constraint = AtomicConstraint.Builder.newInstance()
                .leftExpression(new LiteralExpression("left"))
                .operator(Operator.EQ)
                .rightExpression(new LiteralExpression("right"))
                .build();
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance().action(Action.Builder.newInstance().type("use").build()).constraint(constraint).build())
                .build();
        var event = ContractNegotiationFinalized.Builder.newInstance()
                .contractNegotiationId("negotiation-id")
                .counterPartyId("counter-party-id")
                .counterPartyAddress("http://counter-party")
                .protocol("dataspace-protocol-http:2025-1")
                .contractAgreement(ContractAgreement.Builder.newInstance()
                        .id("agreement-id").providerId("provider-id").consumerId("consumer-id").assetId("asset-id")
                        .policy(policy).build())
                .build();

        var result = receiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        var published = (ContractNegotiationFinalized) published();
        assertThat(published.getContractNegotiationId()).isEqualTo("negotiation-id");
        assertThat(published.getCounterPartyId()).isEqualTo("counter-party-id");
        assertThat(published.getContractAgreement().getProviderId()).isEqualTo("provider-id");
        assertThat(published.getContractAgreement().getPolicy().getPermissions()).hasSize(1)
                .first().satisfies(permission -> assertThat(permission.getConstraints()).hasSize(1));
    }

    @Test
    void shouldPublishContractAgreementRetired() {
        var event = ContractAgreementRetired.Builder.newInstance().contractAgreementId("agreement-id").reason("any").build();

        var result = receiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        assertThat(published()).isInstanceOfSatisfying(ContractAgreementRetired.class,
                retired -> assertThat(retired.getContractAgreementId()).isEqualTo("agreement-id"));
    }

    @Test
    void shouldPublishTransferProcessTerminated() {
        var event = TransferProcessTerminated.Builder.newInstance().transferProcessId("transfer-id").reason("any").build();

        var result = receiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        assertThat(published()).isInstanceOfSatisfying(TransferProcessTerminated.class,
                terminated -> assertThat(terminated.getTransferProcessId()).isEqualTo("transfer-id"));
    }

    @Test
    void shouldIgnoreOtherEvents() {
        var result = receiver.receive("""
                {"id": "any", "at": 1, "type": "TransferProcessRequested", "payload": {"transferProcessId": "any"}}
                """);

        assertThat(result).isSucceeded();
        verifyNoInteractions(eventRouter);
    }

    @Test
    void shouldPublishEventOfParticipantContext_whenParticipantContextIdSet() {
        var participantReceiver = new ControlPlaneEventReceiver(typeManager.getMapper(), eventRouter, "participant-context-id");
        var event = TransferProcessTerminated.Builder.newInstance().transferProcessId("transfer-id").reason("any")
                .participantContextId("participant-context-id").build();

        var result = participantReceiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        assertThat(published()).isInstanceOf(TransferProcessTerminated.class);
    }

    @Test
    void shouldIgnoreEventOfOtherParticipantContext_whenParticipantContextIdSet() {
        var participantReceiver = new ControlPlaneEventReceiver(typeManager.getMapper(), eventRouter, "participant-context-id");
        var event = ContractAgreementRetired.Builder.newInstance().contractAgreementId("agreement-id").reason("any")
                .participantContextId("another-participant-context-id").build();

        var result = participantReceiver.receive(callbackBody(event));

        assertThat(result).isSucceeded();
        verifyNoInteractions(eventRouter);
    }

    @Test
    void shouldFail_whenBodyIsNotAnEnvelope() {
        var result = receiver.receive("{\"any\": \"value\"}");

        assertThat(result).isFailed();
        verifyNoInteractions(eventRouter);
    }

    @Test
    void shouldFail_whenBodyIsNotJson() {
        var result = receiver.receive("not json");

        assertThat(result).isFailed();
        verifyNoInteractions(eventRouter);
    }

    /**
     * The body as the control plane callback sends it: the envelope serialized with the default mapper.
     */
    private String callbackBody(Event event) {
        var envelope = EventEnvelope.Builder.newInstance().id("envelope-id").at(1).payload(event).build();
        return typeManager.writeValueAsString(envelope);
    }

    private Event published() {
        var captor = ArgumentCaptor.forClass(Event.class);
        verify(eventRouter).publish(captor.capture());
        return captor.getValue();
    }

    private static JacksonTypeManager typeManager() {
        var typeManager = new JacksonTypeManager();
        PolicyRegistrationTypes.TYPES.forEach(typeManager::registerTypes);
        return typeManager;
    }
}
