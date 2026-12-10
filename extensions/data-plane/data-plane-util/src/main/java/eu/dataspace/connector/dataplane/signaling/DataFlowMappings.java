package eu.dataspace.connector.dataplane.signaling;

import org.eclipse.edc.connector.dataplane.spi.edr.EndpointDataReferenceServiceRegistry;
import org.eclipse.edc.connector.dataplane.spi.pipeline.PipelineService;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.types.domain.transfer.FlowType;
import org.eclipse.edc.spi.types.domain.transfer.TransferType;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.toSet;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.eclipse.edc.spi.types.domain.transfer.FlowType.PULL;
import static org.eclipse.edc.spi.types.domain.transfer.FlowType.PUSH;

/**
 * Mappings between the Data Plane Signaling messages and the data plane framework ones, shared by the embedded and the
 * standalone data plane, whatever the signaling message representation they receive.
 */
public final class DataFlowMappings {

    public static final String SIGNALING_DATASPACE_CONTEXT = EDC_NAMESPACE + "dataspaceContext";

    /**
     * The property that holds the endpoint of a Data Plane Signaling data address, mirrors the EDC
     * {@code DspDataAddress.DSP_DATA_ADDRESS_ENDPOINT}.
     */
    public static final String SIGNALING_DATA_ADDRESS_ENDPOINT = EDC_NAMESPACE + "endpoint";

    // DataAddress.EDC_DATA_ADDRESS_SECRET was removed in EDC 1.0.0; preserves the pre-1.0 inline-secret property key
    // that the data sink factories still read (e.g. S3DataSinkFactory).
    public static final String EDC_DATA_ADDRESS_SECRET = EDC_NAMESPACE + "secret";

    private DataFlowMappings() {
    }

    /**
     * Builds a {@link DataAddress} out of the data flow metadata (the asset or destination {@code dataplaneMetadata}):
     * the type is the {@code edc:type} property, or the first token of the transfer type.
     */
    public static DataAddress toDataAddress(Map<String, Object> metadata, String transferType) {
        var type = metadata.getOrDefault(EDC_NAMESPACE + "type", transferType.split("-")[0]);
        var builder = DataAddress.Builder.newInstance()
                .type(type.toString());

        metadata.forEach((key, value) -> builder.property(key, value.toString()));

        return builder.build();
    }

    /**
     * Resolves the data address {@code keyName} through the given resolver (the local vault) and, when a secret is
     * found, embeds it inline as {@link #EDC_DATA_ADDRESS_SECRET} so the destination carries its credentials to the
     * provider. Addresses without a {@code keyName} (e.g. a plain HttpData endpoint) are returned unchanged.
     */
    public static DataAddress withResolvedSecret(DataAddress dataAddress, Function<String, String> secretResolver) {
        return ofNullable(dataAddress.getStringProperty(DataAddress.SIMPLE_KEY_NAME))
                .map(secretResolver)
                .map(secret -> dataAddress.toBuilder().property(EDC_DATA_ADDRESS_SECRET, secret).build())
                .orElse(dataAddress);
    }

    /**
     * Parses the combined Data Plane Signaling {@code transferType} string (e.g. {@code "HttpData-PULL"} or
     * {@code "HttpData-PULL-HttpData"}) into a framework {@link TransferType}.
     */
    public static Result<TransferType> transferType(String transferType) {
        if (transferType == null || transferType.isBlank()) {
            return Result.failure("transferType must not be empty");
        }
        var tokens = transferType.split("-");
        if (tokens.length < 2) {
            return Result.failure("Invalid transferType '%s': expected '<destinationType>-<PULL|PUSH>[-<responseChannel>]'".formatted(transferType));
        }
        FlowType flowType;
        try {
            flowType = FlowType.valueOf(tokens[1]);
        } catch (IllegalArgumentException e) {
            return Result.failure("Invalid flow type in transferType '%s': %s".formatted(transferType, tokens[1]));
        }
        return Result.success(new TransferType(tokens[0], flowType));
    }

    /**
     * The transfer types (signaling profiles) the data plane supports, out of its registered sinks and EDR services.
     */
    public static Set<String> supportedTransferTypes(PipelineService pipelineService, EndpointDataReferenceServiceRegistry edrServiceRegistry) {
        var responseTypes = edrServiceRegistry.supportedResponseTypes();
        return Stream.concat(
                toTransferTypes(PULL, edrServiceRegistry.supportedDestinationTypes(), responseTypes),
                toTransferTypes(PUSH, pipelineService.supportedSinkTypes(), responseTypes)
        ).collect(toSet());
    }

    private static Stream<String> toTransferTypes(FlowType flowType, Set<String> types, Set<String> responseTypes) {
        var transferTypes = types.stream().map(it -> "%s-%s".formatted(it, flowType));
        return Stream.concat(transferTypes, responseTypes.stream().flatMap(responseType -> types.stream().map(it -> "%s-%s-%s".formatted(it, flowType, responseType))));
    }
}
