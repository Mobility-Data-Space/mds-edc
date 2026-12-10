package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.domain.Result;
import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.manager.DataPlaneManager;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.response.StatusResult;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The Data Plane SDK callbacks, that delegate the data flow handling to the data plane framework
 * {@link DataPlaneManager}.
 */
public class SdkDataFlowHandlers {

    private final Supplier<DataPlaneManager> dataPlaneManager;
    private final Function<String, String> secretResolver;

    /**
     * Constructor.
     *
     * @param dataPlaneManager the data plane manager supplier: it is provided by an extension that depends on this one
     * @param secretResolver   resolves the destination secrets
     */
    public SdkDataFlowHandlers(Supplier<DataPlaneManager> dataPlaneManager, Function<String, String> secretResolver) {
        this.dataPlaneManager = dataPlaneManager;
        this.secretResolver = secretResolver;
    }

    public Result<DataFlow> onPrepare(DataFlow dataFlow) {
        var message = SdkDataFlowMapper.toProvisionMessage(dataFlow, secretResolver);
        if (message.failed()) {
            return failure("Cannot prepare DataFlow %s: %s".formatted(dataFlow.getId(), message.getFailureDetail()));
        }

        return toResult(dataPlaneManager.get().provision(message.getContent()))
                .map(response -> {
                    if (response.isProvisioning()) {
                        dataFlow.transitionToPreparing();
                    } else {
                        dataFlow.setDataAddress(SdkDataFlowMapper.toSdkDataAddress(response.getDataAddress()));
                    }
                    return dataFlow;
                });
    }

    public Result<DataFlow> onStart(DataFlow dataFlow) {
        var message = SdkDataFlowMapper.toStartMessage(dataFlow);
        if (message.failed()) {
            return failure("Cannot start DataFlow %s: %s".formatted(dataFlow.getId(), message.getFailureDetail()));
        }

        return toResult(dataPlaneManager.get().start(message.getContent()))
                .map(response -> {
                    if (response.isProvisioning()) {
                        dataFlow.transitionToStarting();
                    } else {
                        dataFlow.setDataAddress(SdkDataFlowMapper.toSdkDataAddress(response.getDataAddress()));
                    }
                    return dataFlow;
                });
    }

    public Result<DataFlow> onResume(DataFlow dataFlow) {
        return toResult(dataPlaneManager.get().start(SdkDataFlowMapper.toResumeMessage(dataFlow)))
                .map(response -> {
                    var dataAddress = response.getDataAddress();
                    if (dataAddress != null) {
                        dataFlow.setDataAddress(SdkDataFlowMapper.toSdkDataAddress(dataAddress));
                    }
                    return dataFlow;
                });
    }

    public Result<DataFlow> onSuspend(DataFlow dataFlow) {
        return toResult(dataPlaneManager.get().suspend(dataFlow.getId())).map(v -> dataFlow);
    }

    public Result<DataFlow> onTerminate(DataFlow dataFlow) {
        return toResult(dataPlaneManager.get().terminate(dataFlow.getId(), dataFlow.getTerminationReason())).map(v -> dataFlow);
    }

    /**
     * Consumer side notifications: not acted upon by the data plane framework.
     */
    public Result<DataFlow> acknowledge(DataFlow dataFlow) {
        return Result.success(dataFlow);
    }

    private <T> Result<T> toResult(StatusResult<T> result) {
        if (result.succeeded()) {
            return Result.success(result.getContent());
        }
        return failure(result.getFailureDetail());
    }

    private <T> Result<T> failure(String message) {
        return Result.failure(new EdcException(message));
    }
}
