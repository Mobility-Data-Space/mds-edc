package eu.dataspace.connector.tests.feature;

import org.eclipse.edc.connector.dataplane.spi.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.pipeline.DataSink;
import org.eclipse.edc.connector.dataplane.spi.pipeline.DataSinkFactory;
import org.eclipse.edc.connector.dataplane.spi.pipeline.DataSource;
import org.eclipse.edc.connector.dataplane.spi.pipeline.PipelineService;
import org.eclipse.edc.connector.dataplane.spi.pipeline.StreamResult;
import org.eclipse.edc.connector.dataplane.spi.provision.DeprovisionedResource;
import org.eclipse.edc.connector.dataplane.spi.provision.Deprovisioner;
import org.eclipse.edc.connector.dataplane.spi.provision.ProvisionResource;
import org.eclipse.edc.connector.dataplane.spi.provision.ProvisionedResource;
import org.eclipse.edc.connector.dataplane.spi.provision.Provisioner;
import org.eclipse.edc.connector.dataplane.spi.provision.ProvisionerManager;
import org.eclipse.edc.connector.dataplane.spi.provision.ResourceDefinitionGenerator;
import org.eclipse.edc.connector.dataplane.spi.provision.ResourceDefinitionGeneratorManager;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.response.StatusResult;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static java.util.concurrent.CompletableFuture.completedFuture;

/**
 * Plugs into the data plane under test what the DPS TCK cannot provide, so that the data plane runs its real flows:
 * <ul>
 *     <li>push destinations: the TCK sends its own callback endpoint as the destination of the provider push flows,
 *     that cannot receive any data. The {@value #DISCARD_SINK} sink consumes the source and completes, the
 *     {@value #HOLD_SINK} one keeps the transfer running until the flow is suspended or terminated</li>
 *     <li>asynchronous flows: the data plane answers asynchronously when a resource has to be provisioned. HttpData
 *     sources and destinations that carry the {@value #ASYNC} property get one, that gets provisioned right away by
 *     the state machine</li>
 * </ul>
 */
class DpsTckDataPlaneExtension implements ServiceExtension {

    static final String DISCARD_SINK = "TckDiscard";
    static final String HOLD_SINK = "TckHold";
    static final String ASYNC = "tckAsync";
    private static final String ASYNC_RESOURCE = "TckAsyncResource";

    @Inject
    private PipelineService pipelineService;
    @Inject
    private ResourceDefinitionGeneratorManager resourceDefinitionGeneratorManager;
    @Inject
    private ProvisionerManager provisionerManager;

    @Override
    public void initialize(ServiceExtensionContext context) {
        pipelineService.registerFactory(new TckSinkFactory(DISCARD_SINK, source -> CompletableFuture.supplyAsync(() -> consume(source))));
        pipelineService.registerFactory(new TckSinkFactory(HOLD_SINK, source -> new CompletableFuture<>()));

        resourceDefinitionGeneratorManager.registerProviderGenerator(new AsyncResourceGenerator(DataFlow::getSource, false));
        resourceDefinitionGeneratorManager.registerConsumerGenerator(new AsyncResourceGenerator(DataFlow::getDestination, true));
        provisionerManager.register(new AsyncResourceProvisioner());
        provisionerManager.register(new AsyncResourceDeprovisioner());
    }

    private static StreamResult<Object> consume(DataSource source) {
        var parts = source.openPartStream();
        if (parts.failed()) {
            return StreamResult.error(parts.getFailureDetail());
        }
        try (var stream = parts.getContent()) {
            stream.forEach(part -> {
                try (InputStream input = part.openStream()) {
                    input.transferTo(OutputStream.nullOutputStream());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        return StreamResult.success();
    }

    private record TckSinkFactory(String supportedType, Function<DataSource, CompletableFuture<StreamResult<Object>>> transfer)
            implements DataSinkFactory {

        @Override
        public DataSink createSink(DataFlowStartMessage request) {
            return transfer::apply;
        }

        @Override
        public @NotNull Result<Void> validateRequest(DataFlowStartMessage request) {
            return Result.success();
        }
    }

    /**
     * Generates a resource for the flows whose HttpData address carries the {@value #ASYNC} property. On the consumer
     * side the provisioned resource carries the destination, as the data address to return to the control plane.
     */
    private record AsyncResourceGenerator(Function<DataFlow, DataAddress> dataAddress, boolean consumer)
            implements ResourceDefinitionGenerator {

        @Override
        public String supportedType() {
            return "HttpData";
        }

        @Override
        public ProvisionResource generate(DataFlow dataFlow) {
            var address = dataAddress.apply(dataFlow);
            if (!"true".equals(address.getStringProperty(ASYNC))) {
                return null;
            }
            return ProvisionResource.Builder.newInstance()
                    .flowId(dataFlow.getId())
                    .type(ASYNC_RESOURCE)
                    .dataAddress(consumer ? address : null)
                    .build();
        }
    }

    private static class AsyncResourceProvisioner implements Provisioner {

        @Override
        public String supportedType() {
            return ASYNC_RESOURCE;
        }

        @Override
        public CompletableFuture<StatusResult<ProvisionedResource>> provision(ProvisionResource provisionResource) {
            var provisioned = ProvisionedResource.Builder.from(provisionResource)
                    .dataAddress(provisionResource.getDataAddress())
                    .build();
            return completedFuture(StatusResult.success(provisioned));
        }
    }

    private static class AsyncResourceDeprovisioner implements Deprovisioner {

        @Override
        public String supportedType() {
            return ASYNC_RESOURCE;
        }

        @Override
        public CompletableFuture<StatusResult<DeprovisionedResource>> deprovision(ProvisionResource provisionResource) {
            return completedFuture(StatusResult.success(DeprovisionedResource.Builder.from(provisionResource).build()));
        }
    }
}
