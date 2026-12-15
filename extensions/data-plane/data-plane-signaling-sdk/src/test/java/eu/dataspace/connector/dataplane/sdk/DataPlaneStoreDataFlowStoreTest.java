package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.dataplane.exception.ResourceNotFoundException;
import org.eclipse.edc.connector.dataplane.spi.DataFlowStates;
import org.eclipse.edc.connector.dataplane.spi.store.DataPlaneStore;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class DataPlaneStoreDataFlowStoreTest {

    private final DataPlaneStore dataPlaneStore = mock();
    private final DataPlaneStoreDataFlowStore store = new DataPlaneStoreDataFlowStore(dataPlaneStore);

    @Test
    void findById_shouldReturnTheViewOfTheFrameworkDataFlow() {
        var sdkDataFlow = DataFlow.newInstance().id("flow-id").profile("HttpData-PUSH").controlplaneId("control-plane")
                .callbackAddress(URI.create("http://control-plane/signaling"))
                .metadata(Map.of(EDC_NAMESPACE + "type", "HttpData")).build();
        var message = SdkDataFlowMapper.toStartMessage(sdkDataFlow).getContent();
        when(dataPlaneStore.findById("flow-id")).thenReturn(SdkDataFlowMapperTest.frameworkDataFlow(message, DataFlowStates.COMPLETED));

        var result = store.findById("flow-id");

        assertThat(result.succeeded()).isTrue();
        assertThat(result.getContent().getId()).isEqualTo("flow-id");
        assertThat(result.getContent().getState()).isEqualTo(DataFlow.State.COMPLETED);
        assertThat(result.getContent().getControlplaneId()).isEqualTo("control-plane");
    }

    @Test
    void findById_shouldFail_whenNotFound() {
        when(dataPlaneStore.findById(any())).thenReturn(null);

        var result = store.findById("unknown");

        assertThat(result.failed()).isTrue();
        assertThat(result.getException()).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void save_shouldNotTouchTheFrameworkStore() {
        var result = store.save(DataFlow.newInstance().id("flow-id").build());

        assertThat(result.succeeded()).isTrue();
        verifyNoMoreInteractions(dataPlaneStore);
    }
}
