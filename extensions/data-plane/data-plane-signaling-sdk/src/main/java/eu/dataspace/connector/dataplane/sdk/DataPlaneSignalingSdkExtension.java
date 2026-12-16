package eu.dataspace.connector.dataplane.sdk;

import eu.dataspace.connector.dataplane.signaling.DataFlowMappings;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.eclipse.dataplane.Dataplane;
import org.eclipse.dataplane.domain.registration.AuthorizationProfile;
import org.eclipse.dataplane.domain.registration.ControlPlaneRegistrationMessage;
import org.eclipse.dataplane.domain.registration.DataPlaneRegistrationMessage;
import org.eclipse.dataplane.domain.registration.Oauth2ClientCredentialsAuthorization;
import org.eclipse.dataplane.port.DataPlaneSignalingApiController;
import org.eclipse.dataplane.store.InMemoryControlPlaneStore;
import org.eclipse.dataplane.store.Stores;
import org.eclipse.edc.connector.dataplane.spi.edr.EndpointDataReferenceServiceRegistry;
import org.eclipse.edc.connector.dataplane.spi.manager.DataPlaneManager;
import org.eclipse.edc.connector.dataplane.spi.pipeline.PipelineService;
import org.eclipse.edc.connector.dataplane.spi.port.TransferProcessApiClient;
import org.eclipse.edc.connector.dataplane.spi.store.DataPlaneStore;
import org.eclipse.edc.http.spi.EdcHttpClient;
import org.eclipse.edc.runtime.metamodel.annotation.Configuration;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.runtime.metamodel.annotation.Provides;
import org.eclipse.edc.runtime.metamodel.annotation.Setting;
import org.eclipse.edc.runtime.metamodel.annotation.Settings;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.system.Hostname;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;
import org.eclipse.edc.spi.system.health.HealthCheckResult;
import org.eclipse.edc.spi.system.health.HealthCheckService;
import org.eclipse.edc.spi.system.health.ReadinessProvider;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.web.spi.WebService;
import org.eclipse.edc.web.spi.configuration.PortMapping;
import org.eclipse.edc.web.spi.configuration.PortMappingRegistry;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static java.util.Optional.ofNullable;
import static tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES;

/**
 * Exposes the data plane framework through the Data Plane Signaling API, implemented by the Data Plane SDK, so it can
 * run separately from the control plane.
 * <p>
 * The control plane is registered at boot from the configuration, the data plane registers itself on the control
 * plane at start through its management API, if the registration is enabled. Both directions are authorized with the
 * {@code oauth2_client_credentials} profile: the data plane client id is its component id, the control plane one is
 * its id.
 */
@Extension(DataPlaneSignalingSdkExtension.NAME)
@Provides(TransferProcessApiClient.class)
public class DataPlaneSignalingSdkExtension implements ServiceExtension {

    public static final String NAME = "Data Plane Signaling SDK";

    static final String API_CONTEXT = "signaling";
    static final String OAUTH2_CLIENT_CREDENTIALS = "oauth2_client_credentials";
    private static final int DEFAULT_SIGNALING_PORT = 8186;
    private static final String DEFAULT_SIGNALING_PATH = "/api/signaling";
    private static final String DATAFLOWS_PATH = "/v1/dataflows";
    private static final MediaType TYPE_JSON = MediaType.parse("application/json");

    @Configuration
    private SignalingApiConfiguration apiConfiguration;

    @Setting(key = "edc.dataplane.signaling.endpoint", required = false,
            description = "Base URL through which the control plane reaches the signaling API, without the '/v1/dataflows' path. Defaults to http://<hostname>:<port><path>")
    private String signalingEndpoint;
    @Setting(key = "edc.dataplane.signaling.oauth2.token.url", description = "Token endpoint of the OAuth2 authorization server that authorizes the signaling between control plane and data plane")
    private String tokenUrl;
    @Setting(key = "edc.dataplane.signaling.oauth2.jwks.url", description = "JWKS endpoint of the OAuth2 authorization server, to verify the tokens of the signaling requests")
    private String jwksUrl;
    @Setting(key = "edc.dataplane.signaling.oauth2.issuer", description = "Expected 'iss' claim of the tokens of the signaling requests, as issued by the OAuth2 authorization server")
    private String issuer;
    @Setting(key = "edc.dataplane.signaling.oauth2.audience", required = false,
            description = "Expected 'aud' claim of the tokens of the signaling requests. Defaults to the data plane id ('edc.component.id')")
    private String audience;
    @Setting(key = "edc.dataplane.signaling.oauth2.client.secret.alias", description = "Vault alias of the data plane OAuth2 client secret, whose client id is the data plane id ('edc.component.id')")
    private String clientSecretAlias;

    @Setting(key = "edc.dataplane.controlplane.id", description = "Id of the control plane, that is also its OAuth2 client id")
    private String controlPlaneId;
    @Setting(key = "edc.dataplane.controlplane.oauth2.client.secret.alias", description = "Vault alias of the control plane OAuth2 client secret, sent to the control plane at registration")
    private String controlPlaneClientSecretAlias;
    @Setting(key = "edc.dataplane.controlplane.signaling.url", description = "Base URL of the control plane signaling API (e.g. http://control-plane:8182/api/signaling)")
    private String controlPlaneSignalingUrl;
    @Setting(key = "edc.dataplane.controlplane.registration.enabled", defaultValue = "false",
            description = "Whether the data plane registers itself at start on the control plane management API v4 ('edc.dataplane.controlplane.management.url'), otherwise it has to be registered manually")
    private boolean registrationEnabled;
    @Setting(key = "edc.dataplane.controlplane.management.url", required = false,
            description = "Base URL of the control plane management API, without version (e.g. http://control-plane:8181/api/management)")
    private String controlPlaneManagementUrl;
    @Setting(key = "edc.dataplane.controlplane.management.auth.key.alias", required = false,
            description = "Vault alias of the control plane management API key, used to register the data plane")
    private String controlPlaneManagementAuthKeyAlias;

    @Inject
    private PortMappingRegistry portMappingRegistry;
    @Inject
    private WebService webService;
    @Inject
    private Hostname hostname;
    @Inject
    private Vault vault;
    @Inject
    private DataPlaneStore dataPlaneStore;
    @Inject
    private EdcHttpClient httpClient;
    @Inject
    private TypeManager typeManager;
    @Inject
    private HealthCheckService healthCheckService;

    private final AtomicReference<String> registrationError = new AtomicReference<>("Data plane registration not complete");
    private ServiceExtensionContext context;
    private Dataplane dataplane;
    private String endpoint;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void initialize(ServiceExtensionContext context) {
        this.context = context;
        var portMapping = new PortMapping(API_CONTEXT, apiConfiguration.port(), apiConfiguration.path());
        portMappingRegistry.register(portMapping);

        endpoint = ofNullable(signalingEndpoint)
                .orElseGet(() -> "http://%s:%d%s".formatted(hostname.get(), portMapping.port(), portMapping.path()))
                + DATAFLOWS_PATH;

        var handlers = new SdkDataFlowHandlers(() -> context.getService(DataPlaneManager.class), vault::resolveSecret);

        var objectMapper = JsonMapper.builder()
                .configure(FAIL_ON_UNKNOWN_PROPERTIES, false)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(NON_NULL))
                .build();

        dataplane = Dataplane.newInstance()
                .id(context.getComponentId())
                .endpoint(URI.create(endpoint))
                .stores(new Stores(new DataPlaneStoreDataFlowStore(dataPlaneStore), new InMemoryControlPlaneStore(objectMapper)))
                .registerAuthorization(new Oauth2ClientCredentialsAuthorization(jwksUrl, issuer, ofNullable(audience).orElseGet(context::getComponentId)))
                .onPrepare(handlers::onPrepare)
                .onStart(handlers::onStart)
                .onResume(handlers::onResume)
                .onSuspend(handlers::onSuspend)
                .onTerminate(handlers::onTerminate)
                .onStarted(handlers::acknowledge)
                .onCompleted(handlers::acknowledge)
                .build();

        var controlPlaneAuthorization = new AuthorizationProfile(OAUTH2_CLIENT_CREDENTIALS)
                .withAttribute("tokenEndpoint", tokenUrl)
                .withAttribute("clientId", context.getComponentId())
                .withAttribute("clientSecret", resolveSecret(clientSecretAlias));

        dataplane.registerControlPlane(new ControlPlaneRegistrationMessage(controlPlaneId, URI.create(controlPlaneSignalingUrl), controlPlaneAuthorization))
                .orElseThrow(e -> new EdcException("Cannot register control plane %s: %s".formatted(controlPlaneId, e.getMessage()), e));

        webService.registerResource(API_CONTEXT, new DataPlaneSignalingApiController(dataplane));

        context.registerService(TransferProcessApiClient.class, new SdkTransferProcessApiClient(() -> dataplane));
    }

    @Override
    public void start() {
        var check = (ReadinessProvider) () -> HealthCheckResult.Builder.newInstance()
                .component(NAME)
                .success(registrationError.get() == null, registrationError.get())
                .build();
        healthCheckService.addReadinessProvider(check);

        var monitor = context.getMonitor().withPrefix(NAME);
        if (!registrationEnabled) {
            monitor.info("'edc.dataplane.controlplane.registration.enabled' not set: the data plane %s must be registered on the control plane with the endpoint %s"
                    .formatted(context.getComponentId(), endpoint));
            registrationError.set(null);
            return;
        }
        if (controlPlaneManagementUrl == null) {
            throw new EdcException("The data plane registration ('edc.dataplane.controlplane.registration.enabled') needs 'edc.dataplane.controlplane.management.url'");
        }

        register(monitor)
                .onSuccess(v -> registrationError.set(null))
                .onFailure(f -> registrationError.set(f.getFailureDetail()))
                .orElseThrow(f -> new EdcException("Cannot register data plane on the control plane: " + f.getFailureDetail()));
    }

    /**
     * Registers the data plane on the control plane through the management API, with the transfer types it supports
     * and the authorization profile the control plane has to use to call it.
     */
    private Result<Void> register(Monitor monitor) {
        var profiles = DataFlowMappings.supportedTransferTypes(context.getService(PipelineService.class),
                context.getService(EndpointDataReferenceServiceRegistry.class));

        var authorization = new AuthorizationProfile(OAUTH2_CLIENT_CREDENTIALS)
                .withAttribute("tokenEndpoint", tokenUrl)
                .withAttribute("clientId", controlPlaneId)
                .withAttribute("clientSecret", resolveSecret(controlPlaneClientSecretAlias))
                .withAttribute("jwksUri", jwksUrl);

        var registration = new DataPlaneRegistrationMessage(context.getComponentId(), URI.create(endpoint), profiles, Set.of(), authorization);

        var requestBuilder = new Request.Builder()
                .url(controlPlaneManagementUrl + "/v4/dataplanes")
                .put(RequestBody.create(typeManager.writeValueAsString(registration), TYPE_JSON));
        ofNullable(controlPlaneManagementAuthKeyAlias).map(this::resolveSecret)
                .ifPresent(key -> requestBuilder.header("x-api-key", key));

        try (var response = httpClient.execute(requestBuilder.build())) {
            if (response.isSuccessful()) {
                monitor.debug("Data plane %s registered with profiles %s".formatted(context.getComponentId(), profiles));
                return Result.success();
            }
            return Result.failure("Control plane responded %d: %s".formatted(response.code(), response.body().string()));
        } catch (Exception e) {
            return Result.failure("Control plane not reachable: " + e.getMessage());
        }
    }

    private String resolveSecret(String alias) {
        return ofNullable(vault.resolveSecret(alias))
                .orElseThrow(() -> new EdcException("No secret found in the vault for alias '%s'".formatted(alias)));
    }

    @Settings
    record SignalingApiConfiguration(
            @Setting(key = "web.http." + API_CONTEXT + ".port", description = "Port for " + API_CONTEXT + " api context", defaultValue = DEFAULT_SIGNALING_PORT + "")
            int port,
            @Setting(key = "web.http." + API_CONTEXT + ".path", description = "Path for " + API_CONTEXT + " api context", defaultValue = DEFAULT_SIGNALING_PATH)
            String path
    ) {

    }
}
