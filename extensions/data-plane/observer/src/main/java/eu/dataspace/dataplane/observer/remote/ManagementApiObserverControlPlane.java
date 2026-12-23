package eu.dataspace.dataplane.observer.remote;

import eu.dataspace.dataplane.observer.ObserverConfig;
import eu.dataspace.dataplane.observer.ObserverControlPlane;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.eclipse.edc.http.spi.EdcHttpClient;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.jetbrains.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.StreamSupport;

/**
 * The control plane reached through its management API, as for a standalone data plane: the v5 one, on the resources of
 * the participant context, when the participant context id is set, as for a multi-participant control plane, the v4
 * one otherwise.
 */
public class ManagementApiObserverControlPlane implements ObserverControlPlane {

    static final String MANAGEMENT_CONTEXT = "https://w3id.org/edc/connector/management/v2";
    private static final MediaType APPLICATION_JSON = MediaType.get("application/json");
    private static final String FINALIZED = "FINALIZED";
    private static final String ODRL_NAMESPACE = "http://www.w3.org/ns/odrl/2/";

    private final EdcHttpClient httpClient;
    private final String managementUrl;
    private final @Nullable String participantContextId;
    private final ManagementApiAuthorization authorization;
    private final ObjectMapper mapper;
    private final Executor executor;
    private final Monitor monitor;

    /**
     * @param managementUrl        base URL of the control plane management API, without version
     * @param participantContextId the participant context whose resources are managed through the v5 API, null to use
     *                             the v4 API
     * @param authorization        the headers that authorize the calls
     */
    public ManagementApiObserverControlPlane(EdcHttpClient httpClient, String managementUrl, @Nullable String participantContextId,
                                             ManagementApiAuthorization authorization, ObjectMapper mapper, Executor executor,
                                             Monitor monitor) {
        this.httpClient = httpClient;
        this.managementUrl = managementUrl;
        this.participantContextId = participantContextId;
        this.authorization = authorization;
        this.mapper = mapper;
        this.executor = executor;
        this.monitor = monitor;
    }

    @Override
    public boolean hasObserverAgreement(ObserverConfig configuration) {
        var query = query(List.of(
                criterion("counterPartyId", configuration.id()),
                criterion("counterPartyAddress", configuration.url()),
                criterion("contractAgreement.assetId", configuration.datasetId())
        ));

        var negotiations = post(query, "contractnegotiations", "request")
                .orElseThrow(f -> new EdcException("Cannot setup DFRS observer: " + f.getFailureDetail()));

        return StreamSupport.stream(negotiations.spliterator(), false)
                .anyMatch(negotiation -> FINALIZED.equals(negotiation.path("state").asString(null)));
    }

    @Override
    public void negotiateObserverOffer(ObserverConfig configuration, ParticipantContext participantContext) {
        CompletableFuture.runAsync(() -> negotiate(configuration, participantContext)
                        .orElseThrow(f -> new EdcException("DFRS Observer Agreement setup failure: " + f.getFailureDetail())), executor)
                .exceptionally(throwable -> {
                    monitor.severe("DFRS Observer agreement cannot be setup", throwable);
                    return null;
                });
    }

    @Override
    public Result<Void> initiateObserverTransfer(ObserverConfig configuration, ParticipantContext participantContext, String contractAgreementId) {
        var request = body("TransferRequest")
                .put(protocolProperty(), configuration.profile())
                .put("counterPartyAddress", configuration.url())
                .put("contractId", contractAgreementId)
                .put("transferType", configuration.transferProfile());

        return post(request, "transferprocesses").mapEmpty();
    }

    @Override
    public @Nullable String agreementProviderId(String contractAgreementId) {
        return get("contractagreements", contractAgreementId)
                .map(agreement -> agreement.path("providerId").asString(null))
                .orElse(f -> null);
    }

    @Override
    public boolean isConsumerTransferOnAsset(String transferProcessId, String assetId) {
        return get("transferprocesses", transferProcessId)
                .map(transfer -> "CONSUMER".equals(transfer.path("type").asString(null))
                        && assetId.equals(transfer.path("assetId").asString(null)))
                .orElse(f -> false);
    }

    private Result<Void> negotiate(ObserverConfig configuration, ParticipantContext participantContext) {
        var datasetRequest = body("DatasetRequest")
                .put("@id", configuration.datasetId())
                .put("counterPartyId", configuration.id())
                .put("counterPartyAddress", configuration.url())
                .put(protocolProperty(), configuration.profile());

        return post(datasetRequest, "catalog", "dataset", "request")
                .compose(dataset -> contractRequest(configuration, participantContext, dataset))
                .compose(request -> post(request, "contractnegotiations"))
                .mapEmpty();
    }

    /**
     * The contract request on the first offer of the dataset, expressed with the management context. With the v4 API
     * the offer keeps the dataset's own context, nested in it, so that the control plane reads it as it wrote it. The
     * v5 API validates the request as written, in the compact form of the management context, the one of the dataset
     * it returns: the parties are plain ids, as its schema requires.
     */
    private Result<ObjectNode> contractRequest(ObserverConfig configuration, ParticipantContext participantContext, JsonNode dataset) {
        var policies = dataset.path("hasPolicy");
        var offer = policies.isArray() ? policies.path(0) : policies;
        if (!offer.isObject()) {
            return Result.failure("DFRS Dataset contains no offers");
        }

        var policy = (ObjectNode) offer.deepCopy();
        if (isV5()) {
            policy.put("assigner", configuration.id());
            policy.put("target", configuration.datasetId());
        } else {
            if (dataset.hasNonNull("@context")) {
                policy.set("@context", dataset.get("@context"));
            }
            setParty(policy, "assigner", configuration.id());
            setParty(policy, "assignee", participantContext.getIdentity());
            setParty(policy, "target", configuration.datasetId());
        }

        var request = body("ContractRequest")
                .put("counterPartyAddress", configuration.url())
                .put(protocolProperty(), configuration.profile());
        request.set("policy", policy);

        return Result.success(request);
    }

    /**
     * Sets the ODRL attribute with its full IRI, as the offer's context may not define it, replacing the values it may
     * already have.
     */
    private void setParty(ObjectNode policy, String attribute, String id) {
        policy.remove(List.of(attribute, "odrl:" + attribute, ODRL_NAMESPACE + attribute));
        policy.set(ODRL_NAMESPACE + attribute, mapper.createObjectNode().put("@id", id));
    }

    private ObjectNode query(List<ObjectNode> criteria) {
        var query = body("QuerySpec");
        var filter = query.putArray("filterExpression");
        criteria.forEach(filter::add);
        return query;
    }

    /**
     * A request body of the type, expressed with the management context: the v5 API accepts it only as an array.
     */
    private ObjectNode body(String type) {
        var body = mapper.createObjectNode();
        if (isV5()) {
            body.putArray("@context").add(MANAGEMENT_CONTEXT);
        } else {
            body.put("@context", MANAGEMENT_CONTEXT);
        }
        return body.put("@type", type);
    }

    /**
     * The request property that carries the configured profile: the dataspace profile id (e.g.
     * {@code http-dsp-profile-2025-1}) for the v5 API, the protocol (e.g. {@code dataspace-protocol-http:2025-1}) for
     * the v4 one.
     */
    private String protocolProperty() {
        return isV5() ? "profile" : "protocol";
    }

    private boolean isV5() {
        return participantContextId != null;
    }

    private ObjectNode criterion(String operandLeft, String operandRight) {
        return mapper.createObjectNode()
                .put("@type", "Criterion")
                .put("operandLeft", operandLeft)
                .put("operator", "=")
                .put("operandRight", operandRight);
    }

    private Result<JsonNode> post(JsonNode body, String... pathSegments) {
        return request(pathSegments)
                .map(builder -> builder.post(RequestBody.create(mapper.writeValueAsString(body), APPLICATION_JSON)).build())
                .compose(this::execute);
    }

    private Result<JsonNode> get(String... pathSegments) {
        return request(pathSegments).map(builder -> builder.get().build()).compose(this::execute);
    }

    private Result<Request.Builder> request(String... pathSegments) {
        return authorization.headers()
                .map(headers -> {
                    var builder = new Request.Builder().url(url(pathSegments));
                    headers.forEach(builder::header);
                    return builder;
                });
    }

    /**
     * The URL of the resource: {@code <management>/v5/participants/<participant context id>/<path>} for the v5 API,
     * {@code <management>/v4/<path>} for the v4 one, every segment encoded.
     */
    private HttpUrl url(String... pathSegments) {
        var url = HttpUrl.get(managementUrl).newBuilder();
        if (!isV5()) {
            url.addPathSegment("v4");
        } else {
            url.addPathSegment("v5").addPathSegment("participants").addPathSegment(participantContextId);
        }
        for (var segment : pathSegments) {
            url.addPathSegment(segment);
        }
        return url.build();
    }

    private Result<JsonNode> execute(Request request) {
        return httpClient.execute(request, this::toJson);
    }

    private Result<JsonNode> toJson(Response response) {
        try {
            var body = response.body().string();
            if (!response.isSuccessful()) {
                return Result.failure("Control plane responded %d on %s: %s".formatted(response.code(), response.request().url(), body));
            }
            return Result.success(body.isBlank() ? mapper.nullNode() : mapper.readTree(body));
        } catch (Exception e) {
            return Result.failure("Cannot read the control plane response: " + e.getMessage());
        }
    }
}
