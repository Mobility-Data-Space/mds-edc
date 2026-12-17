package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.runtime.TestRuntime;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.eclipse.edc.util.io.Ports;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static java.util.Map.entry;
import static org.eclipse.edc.util.io.Ports.getFreePort;

/**
 * A standalone data plane ({@code data-plane-standalone} launcher) of a control plane, that registers itself on the control plane
 * at boot: the control plane must be booted before. It shares the control plane's vault folder, as the components of
 * a connector do, so the secrets stored through the participant (e.g. the data sources' credentials, the transfer
 * proxy keys) are available to it, and its own database.
 */
public class MdsDataPlane implements BeforeAllCallback, AfterAllCallback {

    private final String name;
    private final MdsParticipant controlPlane;
    private final VaultExtension vault;
    private final PostgresqlExtension postgres;
    private final SignalingAuthorizationServerExtension authorizationServer;
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private final List<Supplier<Map<String, String>>> systemProperties = new ArrayList<>();
    private final LazySupplier<Integer> signalingPort = new LazySupplier<>(Ports::getFreePort);
    private final LazySupplier<Integer> apiPort = new LazySupplier<>(Ports::getFreePort);
    private TestRuntime runtime;
    private boolean tokenExchange;

    public MdsDataPlane(String name, MdsParticipant controlPlane, VaultExtension vault, PostgresqlExtension postgres,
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
     * Authorize the signaling with the {@code oauth2_token_exchange} profile instead of {@code oauth2_client_credentials}:
     * configures the control plane too, so it must be called before the control plane boots.
     */
    public MdsDataPlane tokenExchange() {
        tokenExchange = true;
        controlPlane.configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                "edc.dps.oauth2.tokenexchange.subjecttokenpath", authorizationServer.workloadCredentialFile(controlPlane.getId()).toString(),
                "edc.dps.oauth2.tokenexchange.scope", "signaling"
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

    public void boot(RuntimeType type) {
        var vaultFolder = controlPlane.getName();
        Map.of(
                name + "-signaling-client-secret", authorizationServer.registerClient(name, controlPlane.getId()),
                name + "-controlplane-client-secret", authorizationServer.registerClient(controlPlane.getId(), name),
                name + "-management-api-key", controlPlane.getManagementAuthKey()
        ).forEach((key, value) -> vault.storeSecret(vaultFolder, key, value));

        runtime = MdsParticipantFactory.vaultPostgresqlRuntime(type, name, "data-plane-standalone")
                .configurationProvider(() -> vault.getConfig(vaultFolder))
                .configurationProvider(() -> postgres.getConfig(name))
                .configurationProvider(() -> ConfigFactory.fromMap(Map.ofEntries(
                        entry("edc.component.id", name),
                        entry("edc.participant.id", controlPlane.getId()),
                        entry("edc.participant.context.id", controlPlane.getId()),
                        entry("web.http.path", "/api"),
                        entry("web.http.port", apiPort.get() + ""),
                        entry("web.http.signaling.path", "/signaling"),
                        entry("web.http.signaling.port", signalingPort.get() + ""),
                        entry("web.http.public.path", "/public"),
                        entry("web.http.public.port", getFreePort() + ""),
                        entry("edc.core.retry.retries.max", "0"),
                        entry("edc.transfer.proxy.token.verifier.publickey.alias", "public-key-alias"),
                        entry("edc.transfer.proxy.token.signer.privatekey.alias", "private-key-alias"),
                        entry("edc.dataplane.signaling.oauth2.jwks.url", authorizationServer.jwksUrl()),
                        entry("edc.dataplane.signaling.oauth2.issuer", authorizationServer.tokenUrl()),
                        entry("edc.dataplane.controlplane.id", controlPlane.getId()),
                        entry("edc.dataplane.controlplane.signaling.url", controlPlane.getSignalingEndpoint().toString()),
                        entry("edc.dataplane.controlplane.registration.enabled", "true"),
                        entry("edc.dataplane.controlplane.management.url", controlPlane.getManagementEndpoint().toString()),
                        entry("edc.dataplane.controlplane.management.auth.key.alias", name + "-management-api-key")
                )))
                .configurationProvider(() -> ConfigFactory.fromMap(tokenExchange ? Map.of(
                        "edc.dataplane.signaling.authorization", "oauth2_token_exchange",
                        "edc.dataplane.signaling.oauth2.tokenexchange.url", authorizationServer.tokenUrl(),
                        "edc.dataplane.signaling.oauth2.tokenexchange.scope", "signaling",
                        "edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath", authorizationServer.workloadCredentialFile(name).toString()
                ) : Map.of(
                        "edc.dataplane.signaling.oauth2.token.url", authorizationServer.tokenUrl(),
                        "edc.dataplane.signaling.oauth2.client.secret.alias", name + "-signaling-client-secret",
                        "edc.dataplane.controlplane.oauth2.client.secret.alias", name + "-controlplane-client-secret"
                )));
        configurationProviders.forEach(runtime::configurationProvider);
        systemProperties.forEach(runtime::systemProperties);

        runtime.boot();
    }
}
