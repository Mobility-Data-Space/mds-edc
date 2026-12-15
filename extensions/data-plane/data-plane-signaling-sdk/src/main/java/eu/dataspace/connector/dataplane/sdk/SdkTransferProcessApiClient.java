package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.Dataplane;
import org.eclipse.dataplane.domain.Result;
import org.eclipse.edc.connector.dataplane.spi.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.port.TransferProcessApiClient;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.response.ResponseStatus;
import org.eclipse.edc.spi.response.StatusResult;

import java.util.function.Supplier;

/**
 * Notifies the control plane about the data flow progress through the Data Plane SDK, that calls the control plane
 * signaling API.
 */
public class SdkTransferProcessApiClient implements TransferProcessApiClient {

    private final Supplier<Dataplane> dataplane;

    public SdkTransferProcessApiClient(Supplier<Dataplane> dataplane) {
        this.dataplane = dataplane;
    }

    @Override
    public StatusResult<Void> completed(DataFlow dataFlow) {
        return toStatusResult(dataplane.get().notifyCompleted(dataFlow.getId()));
    }

    @Override
    public StatusResult<Void> failed(DataFlow dataFlow, String reason) {
        return toStatusResult(dataplane.get().notifyErrored(dataFlow.getId(), new EdcException(reason)));
    }

    @Override
    public StatusResult<Void> provisioned(DataFlow dataFlow) {
        var dataAddress = SdkDataFlowMapper.toSdkDataAddress(dataFlow.provisionedDataAddress());
        if (dataFlow.isConsumer()) {
            return toStatusResult(dataplane.get().notifyPrepared(dataFlow.getId(), flow -> {
                flow.setDataAddress(dataAddress);
                return Result.success(flow);
            }));
        }

        return toStatusResult(dataplane.get().notifyStarted(dataFlow.getId(), flow -> {
            flow.setDataAddress(dataAddress);
            return Result.success(flow);
        }));
    }

    private StatusResult<Void> toStatusResult(Result<Void> result) {
        if (result.succeeded()) {
            return StatusResult.success();
        }
        return StatusResult.failure(ResponseStatus.ERROR_RETRY, result.getException().getMessage());
    }
}
