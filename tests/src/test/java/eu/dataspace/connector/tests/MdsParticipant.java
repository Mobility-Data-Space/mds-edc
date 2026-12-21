package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.runtime.EmbeddedTestRuntime;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.runtime.TestRuntime;
import tools.jackson.core.JacksonException;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import org.eclipse.edc.connector.controlplane.test.system.utils.Participant;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static java.util.Map.entry;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.noConstraintPolicy;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.CONTEXT;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.ID;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.TYPE;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.eclipse.edc.util.io.Ports.getFreePort;

public class MdsParticipant extends Participant implements SignalingControlPlane, BeforeAllCallback, AfterAllCallback, BeforeEachCallback, AfterEachCallback {

    private final LazySupplier<Integer> eventReceiverPort = new LazySupplier<>(Ports::getFreePort);
    private final LazySupplier<Integer> signalingPort = new LazySupplier<>(Ports::getFreePort);
    private final LazySupplier<URI> stsEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/sts"));
    private final String managementAuthKey = UUID.randomUUID().toString();
    private WireMockServer eventReceiver;
    private BiFunction<MdsParticipant, RuntimeType, TestRuntime> runtimeFactory;
    private TestRuntime runtime;
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private final List<Supplier<Map<String, String>>> systemProperties = new ArrayList<>();
    private final BlockingQueue<JsonObject> events = new LinkedBlockingDeque<>();
    private boolean eventReceiverEnabled = true;
    private BiConsumer<String, String> externalVault;
    private final List<Supplier<Map<String, String>>> bootSecrets = new ArrayList<>(List.of(
            new LazySupplier<>(MdsParticipant::generateTransferProxyKeys)
    ));

    protected MdsParticipant() {

    }

    /**
     * Boots the runtime with the type declared on the test class, see {@link RuntimeType#of(ExtensionContext)}.
     */
    @Override
    public void beforeAll(ExtensionContext context) {
        boot(RuntimeType.of(context));
    }

    @Override
    public void afterAll(ExtensionContext context) {
        shutdown();
    }

    public void boot(RuntimeType type) {
        if (runtimeFactory != null) {
            runtime = runtimeFactory.apply(this, type);
            configurationProviders.forEach(runtime::configurationProvider);
            systemProperties.forEach(runtime::systemProperties);
            if (externalVault != null) {
                allBootSecrets().forEach(externalVault);
            }
            // start the receiver before the runtime: its port is reserved, not bound, until then, and the outbound
            // connections the runtime opens at boot could take it. It is also ready for the events sent at boot.
            if (eventReceiverEnabled) {
                eventReceiver = new WireMockServer(options().port(eventReceiverPort.get()));
                eventReceiver.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
                eventReceiver.addMockServiceRequestListener((request, response) -> {
                    var bodyAsRawBytes = request.getBodyAsString().getBytes();
                    var event = Json.createReader(new ByteArrayInputStream(bodyAsRawBytes)).readObject();
                    events.add(event);
                });
                eventReceiver.start();
            }
            try {
                runtime.boot();
            } catch (RuntimeException e) {
                shutdown();
                throw e;
            }
        }
    }

    public void shutdown() {
        if (runtime != null) {
            runtime.shutdown();
            runtime = null;
        }
        if (eventReceiver != null) {
            eventReceiver.stop();
            eventReceiver = null;
        }
    }

    @Override
    public void beforeEach(ExtensionContext context) {
    }

    @Override
    public void afterEach(ExtensionContext context) {
        events.clear();
    }

    public Config getConfiguration() {
        var settings = Map.ofEntries(
                entry("edc.participant.id", id),
                entry("edc.participant.context.id", id),
                entry("web.http.path", "/api"),
                entry("web.http.port", getFreePort() + ""),
                entry("web.http.signaling.path", "/signaling"),
                entry("web.http.signaling.port", signalingPort.get() + ""),
                entry("web.http.management.path", controlPlaneManagement.get().getPath()),
                entry("web.http.management.port", controlPlaneManagement.get().getPort() + ""),
                entry("web.http.management.auth.type", "tokenbased"),
                entry("web.http.management.auth.key", managementAuthKey),
                entry("web.http.protocol.path", controlPlaneProtocol.get().getPath()),
                entry("web.http.protocol.port", controlPlaneProtocol.get().getPort() + ""),
                entry("web.http.public.path", "/public"),
                entry("web.http.public.port", getFreePort() + ""),
                entry("edc.core.retry.retries.max", "0"),
                entry("edc.transfer.proxy.token.verifier.publickey.alias", "public-key-alias"),
                entry("edc.transfer.proxy.token.signer.privatekey.alias", "private-key-alias"),

                entry("edc.logginghouse.extension.enabled", "false"),

                // DCP settings
                entry("edc.iam.did.web.use.https", "false"),
                entry("edc.iam.issuer.id", id),
                entry("edc.iam.sts.oauth.client.id", id),
                entry("edc.iam.sts.oauth.client.secret.alias", id + "-sts-client-secret"),
                entry("edc.iam.sts.oauth.token.url", stsEndpoint.get() + "/token"),
                entry("edc.iam.credential.revocation.mimetype", "application/json")
        );

        var config = ConfigFactory.fromMap(settings);

        if (eventReceiverEnabled) {
            var eventReceiverSettings = Map.ofEntries(
                    entry("edc.callback.default.events", "contract"),
                    entry("edc.callback.default.uri", "http://localhost:" + eventReceiverPort.get()),
                    entry("edc.callback.default.transactional", "true")
            );

            return config.merge(ConfigFactory.fromMap(eventReceiverSettings));
        }

        return config;
    }

    @Override
    public URI getSignalingEndpoint() {
        return URI.create("http://localhost:%d/signaling".formatted(signalingPort.get()));
    }

    /**
     * The participant context of an MDS connector has the participant id, see {@code edc.participant.context.id}.
     */
    @Override
    public String getParticipantContextId() {
        return id;
    }

    @Override
    public void registerDataPlane(Map<String, Object> registration) {
        baseManagementRequest()
                .contentType(JSON)
                .body(registration)
                .put("/dataplanes")
                .then()
                .log().ifValidationFails()
                .statusCode(200);
    }

    public URI getManagementEndpoint() {
        return controlPlaneManagement.get();
    }

    public String getManagementAuthKey() {
        return managementAuthKey;
    }

    /**
     * Seed the boot secrets from within the runtime: only for runtimes whose vault cannot be reached from outside
     * (e.g. in-memory).
     */
    public ServiceExtension seedVaultKeys() {
        return SeedVault.fromMap(c -> allBootSecrets());
    }

    /**
     * Store a secret in the participant's vault: through the external vault when configured, so that it works
     * whatever the runtime is, otherwise through the runtime's own vault.
     */
    public void storeSecret(String key, String value) {
        if (externalVault != null) {
            externalVault.accept(key, value);
        } else {
            EmbeddedTestRuntime.getService(runtime, Vault.class).storeSecret(key, value);
        }
    }

    private Map<String, String> allBootSecrets() {
        var secrets = new HashMap<String, String>();
        bootSecrets.forEach(supplier -> secrets.putAll(supplier.get()));
        return secrets;
    }

    /**
     * The keys referenced by the "edc.transfer.proxy.token.*" settings, needed by every participant.
     */
    private static Map<String, String> generateTransferProxyKeys() {
        var keyPair = Crypto.generateKeyPair();
        return Map.of(
                "private-key-alias", Crypto.encode(keyPair.getPrivate()),
                "public-key-alias", Crypto.encode(keyPair.getPublic())
        );
    }

    public String createOffer(Map<String, Object> dataAddressProperties) {
        var assetId = UUID.randomUUID().toString();
        createAsset(assetId, Collections.emptyMap(), dataAddressProperties);
        var noConstraintPolicyId = createPolicyDefinition(noConstraintPolicy());
        createContractDefinition(assetId, UUID.randomUUID().toString(), noConstraintPolicyId, noConstraintPolicyId);
        return assetId;
    }

    @Override
    public String createAsset(String assetId, Map<String, Object> properties, Map<String, Object> dataAddressProperties) {
        var baseProperties = createObjectBuilder(properties)
                .add("dct:title", "any")
                .add("mobilitydcatap:mobilityTheme", createObjectBuilder()
                        .add("mobilitydcatap-theme:data-content-category", "OTHER")
                );

        var requestBody = Json.createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "Asset")
                .add("@id", assetId)
                .add("properties", baseProperties.addAll(createObjectBuilder(properties)))
                .add("dataAddress", Json.createObjectBuilder(dataAddressProperties))
                .build();

        return this.baseManagementRequest()
                .contentType(JSON)
                .body(requestBody)
                .when().post("/assets")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .contentType(JSON)
                .extract().jsonPath()
                .getString(ID);
    }

    public ValidatableResponse retireAgreement(String agreementId) {
        var body = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "RetireAgreement")
                .add("reason", "a good reason")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when()
                .post("/contractagreements/{id}/retire", agreementId)
                .then()
                .log().ifValidationFails();
    }

    public ValidatableResponse unretireAgreement(String agreementId) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .post("/contractagreements/{id}/unretire", agreementId)
                .then()
                .log().ifValidationFails();
    }

    public JsonObject getContractAgreement(String agreementId) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .get("/contractagreements/{id}", agreementId)
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().body().as(JsonObject.class);
    }

    /**
     * Legacy MDS retirement endpoints, deprecated in favour of the EDC contract agreement API.
     */
    @Deprecated
    public ValidatableResponse legacyRetireAgreement(String agreementId) {
        var body = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "AgreementsRetirementEntry")
                .add("agreementId", agreementId)
                .add("reason", "a good reason")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when()
                .post("/contractagreements/retirements")
                .then()
                .log().ifValidationFails();
    }

    @Deprecated
    public ValidatableResponse legacyQueryRetiredAgreements() {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(query)
                .when()
                .post("/contractagreements/retirements/request")
                .then()
                .log().ifValidationFails();
    }

    @Deprecated
    public ValidatableResponse legacyReactivateAgreement(String agreementId) {
        return baseManagementRequest()
                .when()
                .delete("/contractagreements/retirements/{id}", agreementId)
                .then()
                .log().ifValidationFails();
    }

    public JsonArray requestDataFlows() {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(query)
                .when()
                .post("/dataflows/request")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().body().as(JsonArray.class);
    }

    public ValidatableResponse getDataFlowDataAddress(String dataFlowId) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .get("/dataflows/{id}/dataaddress", dataFlowId)
                .then()
                .log().ifValidationFails();
    }

    public String createDataSource(String name, String type, Map<String, Object> properties) {
        var body = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "DataSource")
                .add("name", name)
                .add("type", type)
                .add("properties", createObjectBuilder(properties))
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when()
                .post("/datasources")
                .then()
                .log().ifValidationFails()
                .statusCode(201)
                .extract().jsonPath().getString(ID);
    }

    public ValidatableResponse updateDataSource(String id, String name, String type, Map<String, Object> properties) {
        var body = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "DataSource")
                .add(ID, id)
                .add("name", name)
                .add("type", type)
                .add("properties", createObjectBuilder(properties))
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when()
                .put("/datasources")
                .then()
                .log().ifValidationFails();
    }

    public ValidatableResponse getDataSource(String id) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .get("/datasources/{id}", id)
                .then()
                .log().ifValidationFails();
    }

    public JsonArray requestDataSources() {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(query)
                .when()
                .post("/datasources/request")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().body().as(JsonArray.class);
    }

    public ValidatableResponse deleteDataSource(String id) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .delete("/datasources/{id}", id)
                .then()
                .log().ifValidationFails();
    }

    public JsonObject getTransferProcess(String transferProcessId) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .get("/transferprocesses/{id}", transferProcessId)
                .then().statusCode(200).extract().body().as(JsonObject.class);
    }

    public JsonObject getContractNegotiation(String id) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .get("/contractnegotiations/{id}", id)
                .then().statusCode(200).extract().body().as(JsonObject.class);
    }

    public JsonArray getContractNegotiations(JsonObject query) {
        return baseManagementRequest()
                .contentType(JSON)
                .body(query)
                .when()
                .post("/contractnegotiations/request")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract()
                .body()
                .as(JsonArray.class);
    }

    public JsonArray getContractNegotiationsWith(String counterPartyId) {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .add("filterExpression", createObjectBuilder()
                        .add(TYPE, "Criterion")
                        .add("operandLeft", "counterPartyId")
                        .add("operator", "=")
                        .add("operandRight", counterPartyId)
                )
                .build();

        return getContractNegotiations(query);
    }

    public JsonObject getPendingNegotiation(String negotiationId) {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .add("filterExpression", createArrayBuilder()
                        .add(createObjectBuilder()
                                .add(TYPE, "Criterion")
                                .add("operandLeft", "pending")
                                .add("operator", "=")
                                .add("operandRight", true)
                        )
                )
                .build();

        return getContractNegotiations(query).stream()
                .map(JsonValue::asJsonObject)
                .filter(it -> it.getString(ID).equals(negotiationId))
                .findAny()
                .orElse(null);
    }

    public JsonArray getTransferProcessesOnAgreement(String contractAgreementId) {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .add("filterExpression", createObjectBuilder()
                        .add(TYPE, "Criterion")
                        .add("operandLeft", "contractId")
                        .add("operator", "=")
                        .add("operandRight", contractAgreementId)
                )
                .build();

        return getTransferProcesses(query);
    }

    public JsonArray getTransferProcessesOnAsset(String assetId) {
        var query = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "QuerySpec")
                .add("filterExpression", createObjectBuilder()
                        .add(TYPE, "Criterion")
                        .add("operandLeft", "assetId")
                        .add("operator", "=")
                        .add("operandRight", assetId)
                )
                .build();

        return getTransferProcesses(query);
    }

    @Override
    public JsonArray getCatalogDatasets(Participant provider) {
        var requestBodyBuilder = Json.createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "CatalogRequest")
                .add("counterPartyId", provider.getId())
                .add("counterPartyAddress", provider.getProtocolUrl())
                .add("protocol", this.protocol.name());

        var response = this.baseManagementRequest()
                .contentType(ContentType.JSON)
                .when().body(requestBodyBuilder.build())
                .post("/catalog/request")
                .then().log().ifValidationFails()
                .statusCode(200).extract().body().asString();

        try {
            var responseBody = objectMapper.readValue(response, JsonObject.class);
            var catalog = jsonLd.expand(responseBody).orElseThrow((f) -> new EdcException(f.getFailureDetail()));
            return catalog.getJsonArray("http://www.w3.org/ns/dcat#dataset");
        } catch (JacksonException e) {
            throw new RuntimeException(e);
        }

    }

    public String createAsset(String body) {
        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when().post("/assets")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .contentType(JSON)
                .extract().jsonPath()
                .getString(ID);
    }

    public ValidatableResponse approveNegotiation(String negotiationId) {
        return baseManagementRequest()
                .contentType(JSON)
                .when()
                .post("/contractnegotiations/{id}/approve", negotiationId)
                .then()
                .log().ifValidationFails();
    }

    public ValidatableResponse rejectNegotiation(String negotiationId) {
        var body = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "RejectNegotiation")
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(body)
                .when()
                .post("/contractnegotiations/{id}/reject", negotiationId)
                .then()
                .log().ifValidationFails();
    }

    public String createContractDefinitionWithManualApproval(String assetId, String policyId) {
        var requestBody = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "ContractDefinition")
                .add("accessPolicyId", policyId)
                .add("contractPolicyId", policyId)
                .add("assetsSelector", Json.createArrayBuilder()
                        .add(createObjectBuilder()
                                .add(TYPE, "Criterion")
                                .add("operandLeft", EDC_NAMESPACE + "id")
                                .add("operator", "=")
                                .add("operandRight", assetId)
                                .build())
                        .build())
                .add("privateProperties", Json.createObjectBuilder()
                        .add("manualApproval", "true"))
                .build();

        return baseManagementRequest()
                .contentType(JSON)
                .body(requestBody)
                .when()
                .post("/contractdefinitions")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract().jsonPath().getString(ID);
    }

    /**
     * EDC 1.0.0 removed the dedicated {@code dataDestination} field from the transfer request: the destination is now
     * expressed through {@code dataplaneMetadata}, which the control plane maps into the actual destination data
     * address. This override keeps the {@link Participant} transfer API (e.g. {@code requestAssetFrom().withDestination()})
     * working by translating the destination address into {@code dataplaneMetadata.properties}.
     */
    @Override
    public String initiateTransfer(Participant provider, String contractAgreementId, JsonObject privateProperties,
                                   JsonObject destination, String transferType, JsonArray callbacks) {
        var requestBodyBuilder = createObjectBuilder()
                .add(CONTEXT, managementContext)
                .add(TYPE, "TransferRequest")
                .add("protocol", protocol.name())
                .add("contractId", contractAgreementId)
                .add("connectorId", provider.getId())
                .add("counterPartyAddress", provider.getProtocolUrl());

        if (privateProperties != null) {
            requestBodyBuilder.add("privateProperties", privateProperties);
        }

        if (destination != null) {
            requestBodyBuilder.add("dataplaneMetadata", dataplaneMetadataFrom(destination));
        }

        if (transferType != null) {
            requestBodyBuilder.add("transferType", transferType);
        }

        if (callbacks != null) {
            requestBodyBuilder.add("callbackAddresses", callbacks);
        }

        return baseManagementRequest()
                .contentType(JSON)
                .body(requestBodyBuilder.build())
                .when()
                .post("/transferprocesses")
                .then()
                .log().ifError()
                .statusCode(200)
                .extract().body().jsonPath().getString(ID);
    }

    private JsonObject dataplaneMetadataFrom(JsonObject destination) {
        var properties = createObjectBuilder();
        destination.forEach((key, value) -> {
            if (!TYPE.equals(key)) {
                properties.add(key, value);
            }
        });

        return createObjectBuilder()
                .add(TYPE, "DataplaneMetadata")
                .add("properties", properties)
                .build();
    }

    public JsonObject waitForEvent(String eventType) {
        try {
            do {
                var event = events.poll(timeout.getSeconds(), TimeUnit.SECONDS);
                if (event == null) {
                    throw new TimeoutException("No event of type " + eventType + " received");
                }
                if (Objects.equals(event.getString("type"), eventType)) {
                    return event;
                }
            } while (true);

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Add a configuration provider to the runtime, on top of the ones it is created with.
     */
    public MdsParticipant configurationProvider(Supplier<Config> configurationProvider) {
        configurationProviders.add(configurationProvider);
        return this;
    }

    public MdsParticipant systemProperties(Supplier<Map<String, String>> systemProperties) {
        this.systemProperties.add(systemProperties);
        return this;
    }

    /**
     * Secrets the runtime needs at boot: stored in the external vault before boot, as an operator would provision
     * them, or seeded from within the runtime by {@link #seedVaultKeys()}.
     */
    public MdsParticipant bootSecrets(Supplier<Map<String, String>> secrets) {
        bootSecrets.add(secrets);
        return this;
    }

    public static class Builder extends Participant.Builder<MdsParticipant, Builder> {

        public static Builder newInstance() {
            return new Builder(new MdsParticipant());
        }

        protected Builder(MdsParticipant participant) {
            super(participant);
        }

        @Override
        public MdsParticipant build() {
            participant.managementContext = Json.createValue("https://w3id.org/mobility-dataspace/connector/management/v1");
            participant.enrichManagementRequest = request -> request.header("x-api-key", participant.managementAuthKey);
            return super.build();
        }

        /**
         * Creates the participant's runtime of the given type, at every boot.
         */
        public Builder runtime(BiFunction<MdsParticipant, RuntimeType, TestRuntime> runtimeFactory) {
            participant.runtimeFactory = runtimeFactory;
            return this;
        }

        /**
         * The vault the runtime is configured with, reachable from outside the runtime: the boot secrets get stored
         * there before boot.
         */
        public Builder externalVault(BiConsumer<String, String> externalVault) {
            participant.externalVault = externalVault;
            return this;
        }

        public Builder bootSecrets(Supplier<Map<String, String>> secrets) {
            participant.bootSecrets(secrets);
            return this;
        }

    }

}
