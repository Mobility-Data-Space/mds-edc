package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.domain.Result;
import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.dataplane.exception.ResourceNotFoundException;
import org.eclipse.dataplane.store.DataFlowStore;
import org.eclipse.edc.connector.dataplane.spi.store.DataPlaneStore;

/**
 * Adapts the data plane framework {@link DataPlaneStore} to the Data Plane SDK {@link DataFlowStore}, so that the data
 * flows are stored once, by the framework.
 * <p>
 * The SDK data flow is a read-only view of the framework one: the framework state machine owns the data flow, the
 * SDK attributes it doesn't model are set at creation, through the framework messages (see {@link SdkDataFlowMapper}).
 * Saving is then a no-op, which also prevents the SDK from overwriting a data flow the state machine is processing.
 */
public class DataPlaneStoreDataFlowStore implements DataFlowStore {

    private final DataPlaneStore store;

    public DataPlaneStoreDataFlowStore(DataPlaneStore store) {
        this.store = store;
    }

    @Override
    public Result<Void> save(DataFlow dataFlow) {
        return Result.success();
    }

    @Override
    public Result<DataFlow> findById(String flowId) {
        var dataFlow = store.findById(flowId);
        if (dataFlow == null) {
            return Result.failure(new ResourceNotFoundException("DataFlow %s not found".formatted(flowId)));
        }
        return Result.success(SdkDataFlowMapper.toSdkDataFlow(dataFlow));
    }
}
