package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.runtime.EmbeddedTestRuntime;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.runtime.TestRuntime;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static java.util.Map.entry;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * A standalone data plane ({@code data-plane-standalone} launcher) of a control plane, an MDS connector or a vanilla EDC
 * one. At boot it gets registered on the control plane, and the control plane on it, as an operator would do: the
 * control plane must be booted before. It shares the control plane's vault folder, as the components of
 * a connector do, so the secrets stored through the participant (e.g. the data sources' credentials) are available to
 * it, and its own database. The keys of the EDR tokens it issues are its own: a vanilla control plane has none.
 */
public class MdsDataPlane implements BeforeAllCallback, AfterAllCallback {

    /**
     * The transfer types the {@code data-plane-standalone} supports, as it logs them at start.
     */
    private static final Set<String> TRANSFER_TYPES = Set.of(
            "HttpData-PULL", "HttpData-PULL-HttpData", "Kafka-PULL", "Kafka-PULL-HttpData",
            "HttpData-PUSH", "HttpData-PUSH-HttpData", "AmazonS3-PUSH", "AmazonS3-PUSH-HttpData",
            "AzureStorage-PUSH", "AzureStorage-PUSH-HttpData"
    );

    private final String name;
    private final SignalingControlPlane controlPlane;
    private final VaultExtension vault;
    private final PostgresqlExtension postgres;
    private final SignalingAuthorizationServerExtension authorizationServer;
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private final List<Supplier<Map<String, String>>> systemProperties = new ArrayList<>();
    private final LazySupplier<Integer> signalingPort = new LazySupplier<>(Ports::getFreePort);
    private final LazySupplier<Integer> apiPort = new LazySupplier<>(Ports::getFreePort);
    private final LazySupplier<Integer> managementPort = new LazySupplier<>(Ports::getFreePort);
    private final String managementAuthKey = "data-plane-management-key";
    private static final String MANAGEMENT_AUDIENCE = "mds-data-plane-management";
    private TestRuntime runtime;
    private boolean tokenExchange;

    public MdsDataPlane(String name, SignalingControlPlane controlPlane, VaultExtension vault, PostgresqlExtension postgres,
                        SignalingAuthorizationServerExtension authorizationServer) {
        this.name = name;
        this.controlPlane = controlPlane;
        this.vault = vault;
        this.postgres = postgres;
        this.authorizationServer = authorizationServer;
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        boot(RuntimeType.of(context));
    }

    @Override
    public void afterAll(ExtensionContext context) {
        shutdown();
    }

    public void shutdown() {
        if (runtime != null) {
            runtime.shutdown();
            runtime = null;
        }
    }

    /**
     * Method that can be overridden to define custom extensions to be loaded at runtime
     *
     * @return custom extensions to be loaded
     */
    public List<ServiceExtension> additionalExtensions() {
        return Collections.emptyList();
    }

    /**
     * Authorize the signaling with the {@code oauth2_token_exchange} profile instead of {@code oauth2_client_credentials}:
     * configures the control plane too, so it must be called before the control plane boots.
     */
    public MdsDataPlane tokenExchange() {
        if (!(controlPlane instanceof MdsParticipant mdsControlPlane)) {
            throw new IllegalStateException("The token exchange is configured only on MDS control planes");
        }
        tokenExchange = true;
        mdsControlPlane.configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                "edc.dps.oauth2.tokenexchange.subjecttokenpath", authorizationServer.workloadCredentialFile(controlPlane.getId()).toString(),
                "edc.dps.oauth2.tokenexchange.scope", "signaling",
                // the control plane accepts only data plane registrations that name its own broker
                "edc.dps.oauth2.tokenexchange.endpoint", authorizationServer.tokenUrl(),
                "edc.dps.oauth2.tokenexchange.issuer", authorizationServer.tokenUrl(),
                "edc.dps.oauth2.tokenexchange.jwksuri", authorizationServer.jwksUrl()
        )));
        return this;
    }

    public MdsDataPlane configurationProvider(Supplier<Config> configurationProvider) {
        configurationProviders.add(configurationProvider);
        return this;
    }

    public MdsDataPlane systemProperties(Supplier<Map<String, String>> systemProperties) {
        this.systemProperties.add(systemProperties);
        return this;
    }

    /**
     * The base URL of the default API context (e.g. the observer events endpoint).
     */
    public URI getApiEndpoint() {
        return URI.create("http://localhost:%d/api".formatted(apiPort.get()));
    }

    /**
     * The base URL of the Data Plane Signaling API, as the control plane calls it.
     */
    public URI getSignalingEndpoint() {
        return URI.create("http://localhost:%d/signaling/v1/dataflows".formatted(signalingPort.get()));
    }

    /**
     * The base URL of the data plane management API (e.g. the control plane registration).
     */
    public URI getManagementEndpoint() {
        return URI.create("http://localhost:%d/management".formatted(managementPort.get()));
    }

    public void boot(RuntimeType type) {
        var vaultFolder = controlPlane.getName();
        var controlPlaneClientSecret = authorizationServer.registerClient(controlPlane.getParticipantContextId(), name);
        vault.storeSecret(vaultFolder, name + "-signaling-client-secret", authorizationServer.registerClient(name, controlPlane.getParticipantContextId()));
        var edrTokenKeyPair = Crypto.generateKeyPair();
        vault.storeSecret(vaultFolder, name + "-edr-private-key", Crypto.encode(edrTokenKeyPair.getPrivate()));
        vault.storeSecret(vaultFolder, name + "-edr-public-key", Crypto.encode(edrTokenKeyPair.getPublic()));

        runtime = MdsParticipantFactory.vaultPostgresqlRuntime(type, name, "data-plane-standalone")
                .configurationProvider(() -> vault.getConfig(vaultFolder))
                .configurationProvider(() -> postgres.getConfig(name))
                .configurationProvider(() -> ConfigFactory.fromMap(Map.ofEntries(
                        entry("edc.component.id", name),
                        entry("edc.participant.id", controlPlane.getId()),
                        entry("edc.participant.context.id", controlPlane.getParticipantContextId()),
                        entry("web.http.path", "/api"),
                        entry("web.http.port", apiPort.get() + ""),
                        entry("web.http.signaling.path", "/signaling"),
                        entry("web.http.signaling.port", signalingPort.get() + ""),
                        entry("web.http.management.path", "/management"),
                        entry("web.http.management.port", managementPort.get() + ""),
                        entry("web.http.public.path", "/public"),
                        entry("web.http.public.port", getFreePort() + ""),
                        entry("edc.core.retry.retries.max", "0"),
                        entry("edc.transfer.proxy.token.verifier.publickey.alias", name + "-edr-public-key"),
                        entry("edc.transfer.proxy.token.signer.privatekey.alias", name + "-edr-private-key"),
                        entry("edc.dataplane.signaling.oauth2.jwks.url", authorizationServer.jwksUrl()),
                        entry("edc.dataplane.signaling.oauth2.issuer", authorizationServer.tokenUrl())
                )))
                .configurationProvider(this::controlPlaneManagementConfiguration)
                .configurationProvider(() -> ConfigFactory.fromMap(tokenExchange ? Map.of(
                        "web.http.management.auth.type", "delegated",
                        "web.http.management.auth.dac.key.url", authorizationServer.jwksUrl(),
                        "web.http.management.auth.dac.audience", MANAGEMENT_AUDIENCE,
                        "edc.dataplane.signaling.authorization", "oauth2_token_exchange",
                        "edc.dataplane.signaling.oauth2.tokenexchange.url", authorizationServer.tokenUrl(),
                        "edc.dataplane.signaling.oauth2.tokenexchange.scope", "signaling",
                        "edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath", authorizationServer.workloadCredentialFile(name).toString()
                ) : Map.of(
                        "web.http.management.auth.type", "tokenbased",
                        "web.http.management.auth.key", managementAuthKey,
                        "edc.dataplane.signaling.oauth2.token.url", authorizationServer.tokenUrl(),
                        "edc.dataplane.signaling.oauth2.client.secret.alias", name + "-signaling-client-secret"
                )));
        configurationProviders.forEach(runtime::configurationProvider);
        systemProperties.forEach(runtime::systemProperties);
        var extensions = additionalExtensions();
        if (!extensions.isEmpty()) {
            if (!(runtime instanceof EmbeddedTestRuntime embedded)) {
                throw new IllegalStateException("Extensions can be added only to a data plane that runs embedded");
            }
            extensions.forEach(extension -> embedded.registerSystemExtension(ServiceExtension.class, extension));
        }

        runtime.boot();

        registerControlPlane();
        registerOnControlPlane(controlPlaneClientSecret);
    }

    /**
     * Register the control plane on the data plane, through the data plane management API: the data plane uses its
     * own configured credentials, so the authorization profile needs only the type. With token exchange, the operator
     * authenticates with a token exchanged for the data plane management audience, otherwise with the API key.
     */
    private void registerControlPlane() {
        var request = given().baseUri(getManagementEndpoint().toString());
        if (tokenExchange) {
            request.header("Authorization", "Bearer " + operatorToken());
        } else {
            request.header("x-api-key", managementAuthKey);
        }
        request.contentType(JSON)
                .body(Map.of(
                        "controlplaneId", controlPlane.getParticipantContextId(),
                        "endpoint", controlPlane.getSignalingEndpoint().toString(),
                        "authorization", Map.of("type", authorizationType())
                ))
                .put("/v1/controlplanes")
                .then()
                .statusCode(200);
    }

    /**
     * The control plane management API, that the observer calls: the v5 one of a vanilla control plane, on its
     * participant context, with the tokens exchanged with the mock authorization server as jwtlet would, the v4 one of
     * an MDS control plane, with its API key.
     */
    private Config controlPlaneManagementConfiguration() {
        if (controlPlane instanceof VanillaControlPlane vanillaControlPlane) {
            var participantContextId = vanillaControlPlane.getParticipantContextId();
            return ConfigFactory.fromMap(Map.of(
                    "edc.dataplane.controlplane.management.url", vanillaControlPlane.getManagementEndpoint().toString(),
                    "edc.dataplane.controlplane.participant.context.id", participantContextId,
                    "edc.dataplane.controlplane.management.tokenexchange.url", authorizationServer.tokenUrl(),
                    "edc.dataplane.controlplane.management.tokenexchange.scope", VanillaControlPlane.MANAGEMENT_SCOPE,
                    "edc.dataplane.controlplane.management.tokenexchange.subjecttokenpath", authorizationServer.workloadCredentialFile(participantContextId).toString()
            ));
        }
        if (!(controlPlane instanceof MdsParticipant mdsControlPlane)) {
            return ConfigFactory.empty();
        }
        vault.storeSecret(controlPlane.getName(), name + "-management-api-key", mdsControlPlane.getManagementAuthKey());
        return ConfigFactory.fromMap(Map.of(
                "edc.dataplane.controlplane.management.url", mdsControlPlane.getManagementEndpoint().toString(),
                "edc.dataplane.controlplane.management.auth.key.alias", name + "-management-api-key"
        ));
    }

    /**
     * Register the data plane on the control plane, through the control plane management API, with the transfer types
     * it supports and the authorization profile the control plane uses to call it.
     */
    private void registerOnControlPlane(String controlPlaneClientSecret) {
        var authorization = new HashMap<String, Object>();
        authorization.put("type", authorizationType());
        authorization.put("jwksUri", authorizationServer.jwksUrl());
        if (tokenExchange) {
            authorization.put("tokenExchangeEndpoint", authorizationServer.tokenUrl());
            authorization.put("issuer", authorizationServer.tokenUrl());
            authorization.put("resource", controlPlane.getId());
            authorization.put("audience", "edcv");
        } else {
            authorization.put("tokenEndpoint", authorizationServer.tokenUrl());
            authorization.put("clientId", controlPlane.getParticipantContextId());
            authorization.put("clientSecret", controlPlaneClientSecret);
        }

        controlPlane.registerDataPlane(Map.of(
                "dataplaneId", name,
                "endpoint", getSignalingEndpoint().toString(),
                "profiles", TRANSFER_TYPES,
                "labels", Set.of(),
                "authorization", authorization
        ));
    }

    /**
     * A token for the data plane management API, exchanged with the operator workload credential as jwtlet would.
     */
    private String operatorToken() {
        var workloadCredentialFile = authorizationServer.workloadCredentialFile("operator");
        String workloadCredential;
        try {
            workloadCredential = Files.readString(workloadCredentialFile);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return given()
                .baseUri(authorizationServer.tokenUrl())
                .contentType("application/x-www-form-urlencoded")
                .formParam("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                .formParam("subject_token", workloadCredential)
                .formParam("subject_token_type", "urn:ietf:params:oauth:token-type:jwt")
                .formParam("resource", "operator")
                .formParam("audience", MANAGEMENT_AUDIENCE)
                .formParam("scope", "data-plane-management")
                .post()
                .then()
                .statusCode(200)
                .extract().jsonPath().getString("access_token");
    }

    private String authorizationType() {
        return tokenExchange ? "oauth2_token_exchange" : "oauth2_client_credentials";
    }
}
