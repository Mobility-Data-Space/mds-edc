package eu.dataspace.connector.dataplane.sdk;

import eu.dataspace.connector.dataplane.signaling.DataFlowMappings;
import org.eclipse.dataplane.domain.dataflow.DataFlow;
import org.eclipse.edc.connector.dataplane.spi.DataFlowStates;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowProvisionMessage;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.eclipse.edc.spi.types.domain.transfer.TransferType;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static eu.dataspace.connector.dataplane.signaling.DataFlowMappings.SIGNALING_DATASPACE_CONTEXT;
import static eu.dataspace.connector.dataplane.signaling.DataFlowMappings.SIGNALING_DATA_ADDRESS_ENDPOINT;
import static eu.dataspace.connector.dataplane.signaling.DataFlowMappings.transferType;
import static eu.dataspace.connector.dataplane.signaling.DataFlowMappings.withResolvedSecret;
import static java.util.Optional.ofNullable;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;

/**
 * Maps the Data Plane SDK {@link DataFlow} onto the data plane framework messages and entity, and back.
 * <p>
 * The SDK attributes that the framework entity does not model (e.g. the control plane id) are kept in the framework
 * data flow properties, so that the framework store is the only storage of the data flows.
 */
public final class SdkDataFlowMapper {

    static final String CONTROLPLANE_ID = EDC_NAMESPACE + "controlplaneId";
    static final String PROFILE = EDC_NAMESPACE + "profile";
    static final String COUNTER_PARTY_ID = EDC_NAMESPACE + "counterPartyId";
    static final String DATAPLANE_PARTICIPANT_ID = EDC_NAMESPACE + "dataplaneParticipantId";

    private SdkDataFlowMapper() {
    }

    /**
     * Builds the framework provision message for a consumer data flow. The destination is carried in the
     * {@code dataplaneMetadata} (the SDK data flow metadata), its {@code keyName} secret is resolved and embedded
     * inline, so the fully resolved address travels to the provider.
     */
    public static Result<DataFlowProvisionMessage> toProvisionMessage(DataFlow dataFlow, Function<String, String> secretResolver) {
        return transferType(dataFlow.getProfile())
                .map(transferType -> {
                    var builder = DataFlowProvisionMessage.Builder.newInstance()
                            .processId(dataFlow.getId())
                            .transferType(transferType)
                            .agreementId(dataFlow.getAgreementId())
                            .assetId(dataFlow.getDatasetId())
                            .participantId(dataFlow.getCounterPartyId())
                            .callbackAddress(dataFlow.getCallbackAddress());

                    properties(dataFlow).forEach(builder::property);

                    ofNullable(dataFlow.getMetadata())
                            .filter(metadata -> !metadata.isEmpty())
                            .map(metadata -> withResolvedSecret(DataFlowMappings.toDataAddress(metadata, dataFlow.getProfile()), secretResolver))
                            .ifPresent(builder::destination);

                    return builder.build();
                });
    }

    /**
     * Builds the framework start message for a provider data flow. The source is built out of the asset
     * {@code dataplaneMetadata}, the destination (for PUSH flows) out of the data address sent by the control plane.
     */
    public static Result<DataFlowStartMessage> toStartMessage(DataFlow dataFlow) {
        var metadata = dataFlow.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return Result.failure("DataFlow %s has no metadata: the source data address cannot be built. Assets must provide the 'dataplaneMetadata'"
                    .formatted(dataFlow.getId()));
        }

        return transferType(dataFlow.getProfile())
                .map(transferType -> {
                    var builder = DataFlowStartMessage.Builder.newInstance()
                            .processId(dataFlow.getId())
                            .transferType(transferType)
                            .agreementId(dataFlow.getAgreementId())
                            .assetId(dataFlow.getDatasetId())
                            .participantId(dataFlow.getCounterPartyId())
                            .callbackAddress(dataFlow.getCallbackAddress())
                            .sourceDataAddress(DataFlowMappings.toDataAddress(metadata, dataFlow.getProfile()));

                    properties(dataFlow).forEach(builder::property);

                    ofNullable(dataFlow.getDataAddress()).map(SdkDataFlowMapper::toDataAddress).ifPresent(builder::destinationDataAddress);

                    return builder.build();
                });
    }

    /**
     * Builds the framework start message that resumes an existing data flow: the framework has no native resume.
     */
    public static DataFlowStartMessage toResumeMessage(DataFlow dataFlow) {
        return DataFlowStartMessage.Builder.newInstance()
                .processId(dataFlow.getId())
                .build();
    }

    /**
     * Builds the SDK view of a framework data flow.
     */
    public static DataFlow toSdkDataFlow(org.eclipse.edc.connector.dataplane.spi.DataFlow dataFlow) {
        var properties = dataFlow.getProperties();
        var type = dataFlow.isConsumer() ? DataFlow.Type.CONSUMER : DataFlow.Type.PROVIDER;
        return DataFlow.newInstance()
                .id(dataFlow.getId())
                .state(toSdkState(DataFlowStates.from(dataFlow.getState()), type))
                .profile(ofNullable(properties.get(PROFILE)).orElseGet(() -> toProfile(dataFlow.getTransferType())))
                .datasetId(dataFlow.getAssetId())
                .agreementId(dataFlow.getAgreementId())
                .participantId(properties.get(DATAPLANE_PARTICIPANT_ID))
                .counterPartyId(properties.get(COUNTER_PARTY_ID))
                .dataspaceContext(properties.get(SIGNALING_DATASPACE_CONTEXT))
                .callbackAddress(dataFlow.getCallbackAddress())
                .controlplaneId(properties.get(CONTROLPLANE_ID))
                .terminationReason(dataFlow.getErrorDetail())
                .type(type)
                .dataAddress(type == DataFlow.Type.CONSUMER ? toSdkDataAddress(dataFlow.getDestination()) : null)
                .build();
    }

    /**
     * Converts an SDK data address to a framework {@link DataAddress}.
     */
    public static DataAddress toDataAddress(org.eclipse.dataplane.domain.DataAddress dataAddress) {
        var builder = DataAddress.Builder.newInstance()
                .type(dataAddress.endpointType());

        ofNullable(dataAddress.endpointProperties())
                .ifPresent(properties -> properties.forEach(property -> builder.property(property.name(), property.value())));

        return builder
                .property(SIGNALING_DATA_ADDRESS_ENDPOINT, dataAddress.endpoint())
                .build();
    }

    /**
     * Converts a framework {@link DataAddress} to an SDK data address, null if the address is null.
     */
    public static org.eclipse.dataplane.domain.DataAddress toSdkDataAddress(DataAddress dataAddress) {
        if (dataAddress == null) {
            return null;
        }

        var properties = dataAddress.getProperties().entrySet().stream()
                .map(entry -> new org.eclipse.dataplane.domain.DataAddress.EndpointProperty("EndpointProperty", entry.getKey(), String.valueOf(entry.getValue())))
                .toList();

        // the endpoint must not be null: a destination address (e.g. HttpData) carries its location in the properties
        var endpoint = ofNullable(dataAddress.getStringProperty(SIGNALING_DATA_ADDRESS_ENDPOINT)).orElse("");

        return new org.eclipse.dataplane.domain.DataAddress(dataAddress.getType(), endpoint, properties);
    }

    /**
     * Maps a framework {@link DataFlowStates} onto the SDK state. The framework {@code NOTIFIED} state is reached by a
     * consumer flow that has nothing to provision, and by a provider flow whose completion has been notified.
     */
    public static DataFlow.State toSdkState(DataFlowStates state, DataFlow.Type type) {
        if (state == null) {
            return DataFlow.State.INITIATING;
        }
        var consumer = type == DataFlow.Type.CONSUMER;
        return switch (state) {
            case PROVISIONING, PROVISION_REQUESTED, PROVISION_NOTIFYING -> consumer ? DataFlow.State.PREPARING : DataFlow.State.STARTING;
            case PROVISIONED -> consumer ? DataFlow.State.PREPARED : DataFlow.State.STARTING;
            case NOTIFIED -> consumer ? DataFlow.State.PREPARED : DataFlow.State.COMPLETED;
            case RECEIVED, STARTED -> DataFlow.State.STARTED;
            case SUSPENDED -> DataFlow.State.SUSPENDED;
            case COMPLETED -> DataFlow.State.COMPLETED;
            case TERMINATED, FAILED, DEPROVISIONING, DEPROVISION_REQUESTED, DEPROVISIONED, DEPROVISION_FAILED -> DataFlow.State.TERMINATED;
        };
    }

    private static Map<String, String> properties(DataFlow dataFlow) {
        var properties = new HashMap<String, String>();
        ofNullable(dataFlow.getControlplaneId()).ifPresent(v -> properties.put(CONTROLPLANE_ID, v));
        ofNullable(dataFlow.getProfile()).ifPresent(v -> properties.put(PROFILE, v));
        ofNullable(dataFlow.getCounterPartyId()).ifPresent(v -> properties.put(COUNTER_PARTY_ID, v));
        ofNullable(dataFlow.getParticipantId()).ifPresent(v -> properties.put(DATAPLANE_PARTICIPANT_ID, v));
        ofNullable(dataFlow.getDataspaceContext()).ifPresent(v -> properties.put(SIGNALING_DATASPACE_CONTEXT, v));
        return properties;
    }

    private static String toProfile(TransferType transferType) {
        if (transferType == null) {
            return null;
        }
        return "%s-%s".formatted(transferType.destinationType(), transferType.flowType());
    }
}
