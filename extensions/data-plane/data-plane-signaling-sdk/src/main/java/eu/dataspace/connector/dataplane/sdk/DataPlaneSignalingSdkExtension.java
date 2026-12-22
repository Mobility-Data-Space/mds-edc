package eu.dataspace.connector.dataplane.sdk;

import eu.dataspace.connector.dataplane.signaling.DataFlowMappings;
import org.eclipse.dataplane.Dataplane;
import org.eclipse.dataplane.authorization.oauth2.tokenexchange.Oauth2TokenExchangeAuthorization;
import org.eclipse.dataplane.domain.registration.Authorization;
import org.eclipse.dataplane.port.DataPlaneRegistrationApiController;
import org.eclipse.dataplane.port.DataPlaneSignalingApiController;
import org.eclipse.dataplane.store.ControlPlaneStore;
import org.eclipse.dataplane.store.Stores;
import org.eclipse.edc.connector.dataplane.spi.edr.EndpointDataReferenceServiceRegistry;
import org.eclipse.edc.connector.dataplane.spi.manager.DataPlaneManager;
import org.eclipse.edc.connector.dataplane.spi.pipeline.PipelineService;
import org.eclipse.edc.connector.dataplane.spi.port.TransferProcessApiClient;
import org.eclipse.edc.connector.dataplane.spi.store.DataPlaneStore;
import org.eclipse.edc.runtime.metamodel.annotation.Configuration;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.runtime.metamodel.annotation.Provides;
import org.eclipse.edc.runtime.metamodel.annotation.Setting;
import org.eclipse.edc.runtime.metamodel.annotation.Settings;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.system.Hostname;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;
import org.eclipse.edc.web.spi.WebService;
import org.eclipse.edc.web.spi.configuration.PortMapping;
import org.eclipse.edc.web.spi.configuration.PortMappingRegistry;

import java.net.URI;
import java.nio.file.Path;

import static java.util.Optional.ofNullable;

/**
 * Exposes the data plane framework through the Data Plane Signaling API, implemented by the Data Plane SDK, so it can
 * run separately from the control plane.
 * <p>
 * No registration is automatic, the operator registers each side on the other: the data plane on the control plane
 * through the control plane management API, the control plane on the data plane through the control plane registration
 * API ({@code PUT /v1/controlplanes}), exposed on the data plane {@value #MANAGEMENT_API_CONTEXT} context, that can be
 * protected with the EDC API authentication ({@code web.http.management.auth.*}). The registered control planes are
 * persisted in the {@link ControlPlaneStore}.
 * <p>
 * Both directions are authorized with the same profile, and the data plane always presents its own configured
 * credentials to the control planes, whatever the attributes of their registration:
 * <ul>
 *     <li>{@code oauth2_client_credentials} (default): the data plane client id is its component id, the control plane
 *     one is its id</li>
 *     <li>{@code oauth2_token_exchange}: each side exchanges its workload credential (e.g. a projected Kubernetes
 *     ServiceAccount token) for a JWT at a token exchange broker like <a href="https://github.com/eclipse-cfm/jwtlet">jwtlet</a>,
 *     the data plane tokens speak for its component id, the control plane ones for its id</li>
 * </ul>
 */
@Extension(DataPlaneSignalingSdkExtension.NAME)
@Provides(TransferProcessApiClient.class)
public class DataPlaneSignalingSdkExtension implements ServiceExtension {

    public static final String NAME = "Data Plane Signaling SDK";

    static final String API_CONTEXT = "signaling";
    static final String MANAGEMENT_API_CONTEXT = "management";
    static final String OAUTH2_CLIENT_CREDENTIALS = "oauth2_client_credentials";
    static final String OAUTH2_TOKEN_EXCHANGE = Oauth2TokenExchangeAuthorization.TYPE;
    static final String DEFAULT_TOKEN_EXCHANGE_AUDIENCE = "edcv";
    static final String DEFAULT_SUBJECT_TOKEN_PATH = "/var/run/secrets/kubernetes.io/serviceaccount/token";
    private static final int DEFAULT_SIGNALING_PORT = 8186;
    private static final String DEFAULT_SIGNALING_PATH = "/api/signaling";
    private static final int DEFAULT_MANAGEMENT_PORT = 8182;
    private static final String DEFAULT_MANAGEMENT_PATH = "/api/management";
    private static final String DATAFLOWS_PATH = "/v1/dataflows";

    @Configuration
    private SignalingApiConfiguration apiConfiguration;
    @Configuration
    private ManagementApiConfiguration managementApiConfiguration;

    @Setting(key = "edc.dataplane.signaling.endpoint", required = false,
            description = "Base URL through which the control plane reaches the signaling API, without the '/v1/dataflows' path. Defaults to http://<hostname>:<port><path>")
    private String signalingEndpoint;
    @Setting(key = "edc.dataplane.signaling.authorization", defaultValue = OAUTH2_CLIENT_CREDENTIALS,
            description = "Authorization profile of the signaling between control plane and data plane: '" + OAUTH2_CLIENT_CREDENTIALS + "' or '" + OAUTH2_TOKEN_EXCHANGE + "'")
    private String authorizationType;
    @Setting(key = "edc.dataplane.signaling.oauth2.jwks.url", description = "JWKS endpoint of the OAuth2 authorization server (or token exchange broker), to verify the tokens of the signaling requests")
    private String jwksUrl;
    @Setting(key = "edc.dataplane.signaling.oauth2.issuer", description = "Expected 'iss' claim of the tokens of the signaling requests, as issued by the OAuth2 authorization server (or token exchange broker)")
    private String issuer;
    @Setting(key = "edc.dataplane.signaling.oauth2.audience", required = false,
            description = "Expected 'aud' claim of the tokens of the signaling requests. Defaults to the data plane id ('edc.component.id') with '" + OAUTH2_CLIENT_CREDENTIALS
                    + "', to 'edc.dataplane.signaling.oauth2.tokenexchange.audience' with '" + OAUTH2_TOKEN_EXCHANGE + "'")
    private String audience;
    @Setting(key = "edc.dataplane.signaling.oauth2.token.url", required = false,
            description = "'" + OAUTH2_CLIENT_CREDENTIALS + "': token endpoint of the OAuth2 authorization server that authorizes the signaling between control plane and data plane")
    private String tokenUrl;
    @Setting(key = "edc.dataplane.signaling.oauth2.client.secret.alias", required = false,
            description = "'" + OAUTH2_CLIENT_CREDENTIALS + "': vault alias of the data plane OAuth2 client secret, whose client id is the data plane id ('edc.component.id')")
    private String clientSecretAlias;
    @Setting(key = "edc.dataplane.signaling.oauth2.tokenexchange.url", required = false,
            description = "'" + OAUTH2_TOKEN_EXCHANGE + "': token exchange endpoint of the broker (e.g. http://jwtlet:8080/token), used by both control plane and data plane")
    private String tokenExchangeUrl;
    @Setting(key = "edc.dataplane.signaling.oauth2.tokenexchange.scope", required = false,
            description = "'" + OAUTH2_TOKEN_EXCHANGE + "': scope requested by the data plane to the broker, the control plane requires the tokens to carry one")
    private String tokenExchangeScope;
    @Setting(key = "edc.dataplane.signaling.oauth2.tokenexchange.audience", defaultValue = DEFAULT_TOKEN_EXCHANGE_AUDIENCE,
            description = "'" + OAUTH2_TOKEN_EXCHANGE + "': audience requested by the data plane to the broker")
    private String tokenExchangeAudience;
    @Setting(key = "edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath", defaultValue = DEFAULT_SUBJECT_TOKEN_PATH,
            description = "'" + OAUTH2_TOKEN_EXCHANGE + "': file of the workload credential (e.g. a projected Kubernetes ServiceAccount token) presented to the broker")
    private String subjectTokenPath;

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
    private ControlPlaneStore controlPlaneStore;

    private ServiceExtensionContext context;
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
        portMappingRegistry.register(new PortMapping(MANAGEMENT_API_CONTEXT, managementApiConfiguration.port(), managementApiConfiguration.path()));

        endpoint = ofNullable(signalingEndpoint)
                .orElseGet(() -> "http://%s:%d%s".formatted(hostname.get(), portMapping.port(), portMapping.path()))
                + DATAFLOWS_PATH;

        var handlers = new SdkDataFlowHandlers(() -> context.getService(DataPlaneManager.class));

        var dataplane = Dataplane.newInstance()
                .id(context.getComponentId())
                .endpoint(URI.create(endpoint))
                .stores(new Stores(new DataPlaneStoreDataFlowStore(dataPlaneStore), controlPlaneStore))
                .registerAuthorization(authorization())
                .onPrepare(handlers::onPrepare)
                .onStart(handlers::onStart)
                .onResume(handlers::onResume)
                .onSuspend(handlers::onSuspend)
                .onTerminate(handlers::onTerminate)
                .onStarted(handlers::onStarted)
                .onCompleted(handlers::onCompleted)
                .build();

        webService.registerResource(API_CONTEXT, new DataPlaneSignalingApiController(dataplane));
        webService.registerResource(MANAGEMENT_API_CONTEXT, new DataPlaneRegistrationApiController(dataplane));

        context.registerService(TransferProcessApiClient.class, new SdkTransferProcessApiClient(() -> dataplane));
    }

    @Override
    public void start() {
        var transferTypes = DataFlowMappings.supportedTransferTypes(context.getService(PipelineService.class),
                context.getService(EndpointDataReferenceServiceRegistry.class));
        context.getMonitor().withPrefix(NAME).info("Data plane %s has to be registered on the control plane with the endpoint %s and the transfer types %s"
                .formatted(context.getComponentId(), endpoint, transferTypes));
    }

    /**
     * The authorization of the signaling requests: verifies the control plane tokens and obtains the data plane ones.
     */
    private Authorization authorization() {
        return switch (authorizationType) {
            case OAUTH2_CLIENT_CREDENTIALS -> {
                required(tokenUrl, "edc.dataplane.signaling.oauth2.token.url");
                required(clientSecretAlias, "edc.dataplane.signaling.oauth2.client.secret.alias");
                yield new ConfiguredClientCredentialsAuthorization(jwksUrl, issuer, expectedAudience(),
                        tokenUrl, context.getComponentId(), () -> resolveSecret(clientSecretAlias));
            }
            case OAUTH2_TOKEN_EXCHANGE -> {
                required(tokenExchangeUrl, "edc.dataplane.signaling.oauth2.tokenexchange.url");
                required(tokenExchangeScope, "edc.dataplane.signaling.oauth2.tokenexchange.scope");
                yield Oauth2TokenExchangeAuthorization.newInstance()
                        .jwksUri(jwksUrl)
                        .issuer(issuer)
                        .audience(expectedAudience())
                        .tokenExchangeEndpoint(tokenExchangeUrl)
                        .resource(context.getComponentId())
                        .exchangeAudience(tokenExchangeAudience)
                        .scope(tokenExchangeScope)
                        .workloadCredentialFile(Path.of(subjectTokenPath))
                        .build();
            }
            default -> throw new EdcException("Unsupported 'edc.dataplane.signaling.authorization' '%s', expected '%s' or '%s'"
                    .formatted(authorizationType, OAUTH2_CLIENT_CREDENTIALS, OAUTH2_TOKEN_EXCHANGE));
        };
    }

    private String expectedAudience() {
        return ofNullable(audience).orElseGet(() -> OAUTH2_TOKEN_EXCHANGE.equals(authorizationType)
                ? tokenExchangeAudience
                : context.getComponentId());
    }

    private void required(String value, String key) {
        if (value == null) {
            throw new EdcException("'%s' is required by the '%s' signaling authorization".formatted(key, authorizationType));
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

    @Settings
    record ManagementApiConfiguration(
            @Setting(key = "web.http." + MANAGEMENT_API_CONTEXT + ".port", description = "Port for " + MANAGEMENT_API_CONTEXT + " api context", defaultValue = DEFAULT_MANAGEMENT_PORT + "")
            int port,
            @Setting(key = "web.http." + MANAGEMENT_API_CONTEXT + ".path", description = "Path for " + MANAGEMENT_API_CONTEXT + " api context", defaultValue = DEFAULT_MANAGEMENT_PATH)
            String path
    ) {

    }
}
