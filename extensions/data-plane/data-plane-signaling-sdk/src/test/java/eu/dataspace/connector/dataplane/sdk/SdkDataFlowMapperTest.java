package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.DataFlowStates;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.eclipse.edc.spi.types.domain.transfer.FlowType;
import org.eclipse.edc.spi.types.domain.transfer.TransferType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static eu.dataspace.connector.dataplane.signaling.DataFlowMappings.SIGNALING_DATA_ADDRESS_ENDPOINT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;

class SdkDataFlowMapperTest {

    @Test
    void toProvisionMessage_shouldMapDestinationFromMetadata_asItIs() {
        var dataFlow = sdkDataFlow("AmazonS3-PUSH")
                .metadata(Map.of(EDC_NAMESPACE + "type", "AmazonS3", EDC_NAMESPACE + "secret", "inline-credentials", EDC_NAMESPACE + "keyName", "vault-alias"))
                .build();

        var result = SdkDataFlowMapper.toProvisionMessage(dataFlow);

        assertThat(result.succeeded()).isTrue();
        var message = result.getContent();
        assertThat(message.getProcessId()).isEqualTo("flow-id");
        assertThat(message.getTransferType()).isEqualTo(new TransferType("AmazonS3", FlowType.PUSH));
        assertThat(message.getCallbackAddress()).isEqualTo(URI.create("http://control-plane/signaling"));
        assertThat(message.getDestination().getType()).isEqualTo("AmazonS3");
        assertThat(message.getDestination().getProperties())
                .containsEntry(EDC_NAMESPACE + "secret", "inline-credentials")
                .containsEntry(EDC_NAMESPACE + "keyName", "vault-alias")
                .hasSize(3);
        assertThat(message.getProperties())
                .containsEntry(SdkDataFlowMapper.CONTROLPLANE_ID, "control-plane")
                .containsEntry(SdkDataFlowMapper.PROFILE, "AmazonS3-PUSH")
                .containsEntry(SdkDataFlowMapper.COUNTER_PARTY_ID, "counter-party");
    }

    @Test
    void toProvisionMessage_shouldFail_whenProfileIsInvalid() {
        var dataFlow = sdkDataFlow("invalid").build();

        var result = SdkDataFlowMapper.toProvisionMessage(dataFlow);

        assertThat(result.failed()).isTrue();
    }

    @Test
    void toStartMessage_shouldMapSourceFromMetadata_andDestinationFromDataAddress() {
        var destination = new org.eclipse.dataplane.domain.DataAddress("HttpData", "",
                List.of(new org.eclipse.dataplane.domain.DataAddress.EndpointProperty("EndpointProperty", EDC_NAMESPACE + "baseUrl", "http://destination")));
        var dataFlow = sdkDataFlow("HttpData-PUSH").dataAddress(destination)
                .metadata(Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "http://source"))
                .build();

        var result = SdkDataFlowMapper.toStartMessage(dataFlow);

        assertThat(result.succeeded()).isTrue();
        var message = result.getContent();
        assertThat(message.getSourceDataAddress().getType()).isEqualTo("HttpData");
        assertThat(message.getSourceDataAddress().getStringProperty(EDC_NAMESPACE + "baseUrl")).isEqualTo("http://source");
        assertThat(message.getDestinationDataAddress().getType()).isEqualTo("HttpData");
        assertThat(message.getDestinationDataAddress().getStringProperty(EDC_NAMESPACE + "baseUrl")).isEqualTo("http://destination");
        assertThat(message.getAssetId()).isEqualTo("asset-id");
        assertThat(message.getAgreementId()).isEqualTo("agreement-id");
    }

    @Test
    void toStartMessage_shouldFail_whenNoMetadata() {
        var result = SdkDataFlowMapper.toStartMessage(sdkDataFlow("HttpData-PUSH").metadata(Map.of()).build());

        assertThat(result.failed()).isTrue();
    }

    @Test
    void toSdkDataFlow_shouldBuildTheViewOfTheFrameworkDataFlow() {
        var message = SdkDataFlowMapper.toStartMessage(sdkDataFlow("HttpData-PULL").metadata(Map.of(EDC_NAMESPACE + "type", "HttpData")).build()).getContent();
        var frameworkDataFlow = frameworkDataFlow(message, DataFlowStates.STARTED);

        var dataFlow = SdkDataFlowMapper.toSdkDataFlow(frameworkDataFlow);

        assertThat(dataFlow.getId()).isEqualTo("flow-id");
        assertThat(dataFlow.getState()).isEqualTo(DataFlow.State.STARTED);
        assertThat(dataFlow.getProfile()).isEqualTo("HttpData-PULL");
        assertThat(dataFlow.getControlplaneId()).isEqualTo("control-plane");
        assertThat(dataFlow.getCallbackAddress()).isEqualTo(URI.create("http://control-plane/signaling"));
        assertThat(dataFlow.getType()).isEqualTo(DataFlow.Type.PROVIDER);
        assertThat(dataFlow.getDatasetId()).isEqualTo("asset-id");
        assertThat(dataFlow.getCounterPartyId()).isEqualTo("counter-party");
    }

    @Test
    void toSdkState_shouldDistinguishConsumerAndProvider() {
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.NOTIFIED, DataFlow.Type.CONSUMER)).isEqualTo(DataFlow.State.COMPLETED);
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.NOTIFIED, DataFlow.Type.PROVIDER)).isEqualTo(DataFlow.State.COMPLETED);
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.PROVISIONED, DataFlow.Type.CONSUMER)).isEqualTo(DataFlow.State.PREPARED);
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.PROVISIONING, DataFlow.Type.CONSUMER)).isEqualTo(DataFlow.State.PREPARING);
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.PROVISIONING, DataFlow.Type.PROVIDER)).isEqualTo(DataFlow.State.STARTING);
        assertThat(SdkDataFlowMapper.toSdkState(DataFlowStates.FAILED, DataFlow.Type.PROVIDER)).isEqualTo(DataFlow.State.TERMINATED);
    }

    @Test
    void dataAddress_shouldRoundTrip() {
        var dataAddress = DataAddress.Builder.newInstance()
                .type("HttpData")
                .property(SIGNALING_DATA_ADDRESS_ENDPOINT, "http://endpoint")
                .property(EDC_NAMESPACE + "authorization", "token")
                .build();

        var sdkDataAddress = SdkDataFlowMapper.toSdkDataAddress(dataAddress);
        var result = SdkDataFlowMapper.toDataAddress(sdkDataAddress);

        assertThat(sdkDataAddress.endpoint()).isEqualTo("http://endpoint");
        assertThat(result.getType()).isEqualTo("HttpData");
        assertThat(result.getStringProperty(SIGNALING_DATA_ADDRESS_ENDPOINT)).isEqualTo("http://endpoint");
        assertThat(result.getStringProperty(EDC_NAMESPACE + "authorization")).isEqualTo("token");
    }

    @Test
    void toSdkDataAddress_shouldDefaultEndpointToEmpty_andMapNullToNull() {
        var dataAddress = DataAddress.Builder.newInstance().type("HttpData").property(EDC_NAMESPACE + "baseUrl", "http://destination").build();

        assertThat(SdkDataFlowMapper.toSdkDataAddress(dataAddress).endpoint()).isEmpty();
        assertThat(SdkDataFlowMapper.toSdkDataAddress(null)).isNull();
    }

    private DataFlow.Builder sdkDataFlow(String profile) {
        return DataFlow.newInstance()
                .id("flow-id")
                .profile(profile)
                .datasetId("asset-id")
                .agreementId("agreement-id")
                .participantId("participant")
                .counterPartyId("counter-party")
                .dataspaceContext("dataspace-protocol-http:2025-1")
                .controlplaneId("control-plane")
                .callbackAddress(URI.create("http://control-plane/signaling"));
    }

    static org.eclipse.edc.connector.dataplane.spi.DataFlow frameworkDataFlow(DataFlowStartMessage message, DataFlowStates state) {
        return org.eclipse.edc.connector.dataplane.spi.DataFlow.Builder.newInstance()
                .id(message.getProcessId())
                .source(message.getSourceDataAddress())
                .destination(message.getDestinationDataAddress())
                .callbackAddress(message.getCallbackAddress())
                .properties(message.getProperties())
                .transferType(message.getTransferType())
                .participantId(message.getParticipantId())
                .assetId(message.getAssetId())
                .agreementId(message.getAgreementId())
                .state(state.code())
                .build();
    }
}
