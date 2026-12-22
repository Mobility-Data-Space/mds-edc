package eu.dataspace.connector.dataplane.sdk;

import jakarta.ws.rs.BadRequestException;
import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.manager.DataPlaneManager;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class SdkDataFlowHandlersTest {

    private final DataPlaneManager dataPlaneManager = mock();
    private final SdkDataFlowHandlers handlers = new SdkDataFlowHandlers(() -> dataPlaneManager);

    @Test
    void onStart_shouldFailWithBadRequest_whenMetadataIsMissing() {
        var dataFlow = sdkDataFlow("HttpData-PULL").build();

        var result = handlers.onStart(dataFlow);

        assertThat(result.succeeded()).isFalse();
        assertThat(result.getException()).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(dataPlaneManager);
    }

    @Test
    void onPrepare_shouldFailWithBadRequest_whenProfileIsInvalid() {
        var dataFlow = sdkDataFlow("invalid").build();

        var result = handlers.onPrepare(dataFlow);

        assertThat(result.succeeded()).isFalse();
        assertThat(result.getException()).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(dataPlaneManager);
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
}
