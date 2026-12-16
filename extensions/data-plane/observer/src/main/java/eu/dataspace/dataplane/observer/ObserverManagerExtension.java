package eu.dataspace.dataplane.observer;

import eu.dataspace.dataplane.observer.remote.ControlPlaneEventReceiver;
import eu.dataspace.dataplane.observer.remote.ManagementApiAuthorization;
import eu.dataspace.dataplane.observer.remote.ManagementApiObserverControlPlane;
import eu.dataspace.dataplane.observer.remote.ObserverEventsApiController;
import eu.dataspace.dataplane.observer.remote.TokenExchangeAuthorization;
import eu.dataspace.dataplane.observer.store.ObserverEventStore;
import org.eclipse.edc.connector.controlplane.services.spi.catalog.CatalogService;
import org.eclipse.edc.connector.controlplane.services.spi.contractagreement.ContractAgreementService;
import org.eclipse.edc.connector.controlplane.services.spi.contractnegotiation.ContractNegotiationService;
import org.eclipse.edc.connector.controlplane.services.spi.transferprocess.TransferProcessService;
import org.eclipse.edc.http.spi.EdcHttpClient;
import org.eclipse.edc.iam.oauth2.spi.client.Oauth2Client;
import org.eclipse.edc.jsonld.spi.JsonLd;
import org.eclipse.edc.participantcontext.single.spi.SingleParticipantContextSupplier;
import org.eclipse.edc.policy.model.PolicyRegistrationTypes;
import org.eclipse.edc.runtime.metamodel.annotation.Configuration;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.runtime.metamodel.annotation.Provider;
import org.eclipse.edc.runtime.metamodel.annotation.Setting;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.event.EventRouter;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.transform.spi.TypeTransformerRegistry;
import org.eclipse.edc.web.spi.WebService;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static java.util.Optional.ofNullable;
import static org.eclipse.edc.spi.constants.CoreConstants.JSON_LD;

/**
 * Provides the {@link ObserverManager}. The observer runs in the data plane: when the control plane runs in the same
 * runtime (embedded data plane) it uses its services and events directly, otherwise (standalone data plane) it uses its
 * management API and receives its events through the control plane callbacks.
 * <p>
 * A standalone data plane with a control plane participant context id
 * ({@code edc.dataplane.controlplane.participant.context.id}), as for a multi-participant control plane, uses the
 * management API v5 on the resources of the participant context, authorized with a token exchanged with
 * <a href="https://github.com/eclipse-cfm/jwtlet">jwtlet</a>, otherwise the management API v4, authorized with the API
 * key.
 */
public class ObserverManagerExtension implements ServiceExtension {

    static final String DEFAULT_CALLBACK_AUTH_KEY = "X-Api-Key";
    static final String DEFAULT_TOKEN_EXCHANGE_AUDIENCE = "edcv";
    static final String DEFAULT_SUBJECT_TOKEN_PATH = "/var/run/secrets/kubernetes.io/serviceaccount/token";

    @Configuration(context = "edc.mds.observer")
    private ObserverConfig observerConfig;

    @Setting(key = "edc.dataplane.controlplane.management.url", required = false,
            description = "Base URL of the control plane management API (e.g. http://control-plane:8181/api/management): the observer of a standalone data plane uses it to negotiate and start the transfer with the observer")
    private String controlPlaneManagementUrl;
    @Setting(key = "edc.dataplane.controlplane.management.auth.key.alias", required = false,
            description = "Vault alias of the control plane management API key, used with the management API v4")
    private String controlPlaneManagementAuthKeyAlias;
    @Setting(key = "edc.dataplane.controlplane.participant.context.id", required = false,
            description = "Participant context the data plane acts for on a multi-participant control plane: when set, the observer uses the management API v5 on its resources, and ignores the events of the other participant contexts")
    private String participantContextId;
    @Setting(key = "edc.dataplane.controlplane.management.tokenexchange.url", required = false,
            description = "Management API v5: token exchange endpoint (e.g. http://jwtlet:8080/token) where the workload credential is exchanged for the token that authorizes the calls")
    private String tokenExchangeUrl;
    @Setting(key = "edc.dataplane.controlplane.management.tokenexchange.scope", required = false,
            description = "Management API v5: scope requested to the token exchange, that has to grant the 'management-api:catalog:read', 'management-api:negotiations:read', 'management-api:negotiations:write', 'management-api:agreements:read', 'management-api:transfers:read' and 'management-api:transfers:write' scopes")
    private String tokenExchangeScope;
    @Setting(key = "edc.dataplane.controlplane.management.tokenexchange.audience", defaultValue = DEFAULT_TOKEN_EXCHANGE_AUDIENCE,
            description = "Management API v5: audience requested to the token exchange")
    private String tokenExchangeAudience;
    @Setting(key = "edc.dataplane.controlplane.management.tokenexchange.subjecttokenpath", defaultValue = DEFAULT_SUBJECT_TOKEN_PATH,
            description = "Management API v5: file of the workload credential (e.g. a projected Kubernetes ServiceAccount token) presented to the token exchange")
    private String subjectTokenPath;
    @Setting(key = "edc.mds.observer.callback.auth.key", defaultValue = DEFAULT_CALLBACK_AUTH_KEY,
            description = "Standalone data plane: header that carries the key of the control plane callbacks, as 'edc.callback.<id>.auth.key' on the control plane")
    private String callbackAuthKey;
    @Setting(key = "edc.mds.observer.callback.auth.code.alias", required = false,
            description = "Standalone data plane: vault alias of the key of the control plane callbacks, whose value is the secret of 'edc.callback.<id>.auth.codeid' on the control plane")
    private String callbackAuthCodeAlias;

    @Inject
    private Monitor monitor;
    @Inject(required = false)
    private ContractNegotiationService negotiationService;
    @Inject(required = false)
    private ContractAgreementService contractAgreementService;
    @Inject(required = false)
    private CatalogService catalogService;
    @Inject(required = false)
    private TransferProcessService transferProcessService;
    @Inject(required = false)
    private JsonLd jsonLd;
    @Inject(required = false)
    private Oauth2Client oauth2Client;
    @Inject
    private SingleParticipantContextSupplier participantContextSupplier;
    @Inject
    private TypeManager typeManager;
    @Inject
    private TypeTransformerRegistry typeTransformerRegistry;
    @Inject
    private EventRouter eventRouter;
    @Inject
    private Vault vault;
    @Inject
    private EdcHttpClient httpClient;
    @Inject
    private ObserverEventStore eventStore;
    @Inject
    private Clock clock;
    @Inject
    private WebService webService;

    private ScheduledExecutorService retryExecutor;

    @Override
    public String name() {
        return "Observer Manager";
    }

    @Override
    public void initialize(ServiceExtensionContext context) {
        if (isControlPlaneLocal() || !observerConfig.isConfigured()) {
            return;
        }

        if (controlPlaneManagementUrl == null) {
            throw new EdcException("The observer of a standalone data plane needs 'edc.dataplane.controlplane.management.url', to negotiate and start the transfer with the observer");
        }
        if (callbackAuthCodeAlias == null) {
            throw new EdcException("The observer of a standalone data plane needs 'edc.mds.observer.callback.auth.code.alias', to authenticate the control plane callbacks");
        }
        if (participantContextId != null) {
            if (tokenExchangeUrl == null || tokenExchangeScope == null) {
                throw new EdcException("The observer of a standalone data plane with 'edc.dataplane.controlplane.participant.context.id' uses the management API v5, and needs 'edc.dataplane.controlplane.management.tokenexchange.url' and 'edc.dataplane.controlplane.management.tokenexchange.scope', to authorize its calls");
            }
            if (oauth2Client == null) {
                throw new EdcException("The observer of a standalone data plane with 'edc.dataplane.controlplane.participant.context.id' uses the management API v5, and needs an OAuth2 client (the 'oauth2-client' module), to authorize its calls");
            }
        }
        // the agreements in the events carry their policy, whose types the control plane registers
        PolicyRegistrationTypes.TYPES.forEach(typeManager::registerTypes);
        var receiver = new ControlPlaneEventReceiver(typeManager.getMapper(), eventRouter, participantContextId);
        webService.registerResource(new ObserverEventsApiController(receiver, callbackAuthKey, () -> vault.resolveSecret(callbackAuthCodeAlias)));
    }

    @Override
    public void shutdown() {
        if (retryExecutor != null) {
            retryExecutor.shutdownNow();
        }
    }

    @Provider
    public ObserverManager observerManager() {
        retryExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            var t = new Thread(r, "observer-event-retry");
            t.setDaemon(true);
            return t;
        });

        return new ObserverManager(
                monitor.withPrefix("observer-manager"),
                participantContextSupplier, () -> typeManager.getMapper(JSON_LD),
                eventRouter, vault, httpClient, clock, eventStore, retryExecutor,
                controlPlane());
    }

    private ObserverControlPlane controlPlane() {
        if (isControlPlaneLocal()) {
            var registry = typeTransformerRegistry.forContext("dsp-api:2025-1");
            var observerNegotiationService = new ObserverNegotiationService(catalogService, registry, negotiationService,
                    monitor, () -> typeManager.getMapper(JSON_LD), jsonLd);
            return new LocalObserverControlPlane(observerNegotiationService, transferProcessService, contractAgreementService);
        }

        // not set only when the observer is not configured, and so never activated
        var managementUrl = ofNullable(controlPlaneManagementUrl).orElse("");
        return new ManagementApiObserverControlPlane(httpClient, managementUrl, participantContextId, managementApiAuthorization(),
                typeManager.getMapper(), retryExecutor, monitor.withPrefix("observer-control-plane"));
    }

    private ManagementApiAuthorization managementApiAuthorization() {
        if (participantContextId != null) {
            return new TokenExchangeAuthorization(oauth2Client, tokenExchangeUrl, participantContextId, tokenExchangeAudience,
                    tokenExchangeScope, Path.of(subjectTokenPath));
        }
        return () -> Result.success(ofNullable(controlPlaneManagementAuthKeyAlias).map(vault::resolveSecret)
                .map(key -> Map.of("x-api-key", key))
                .orElse(Map.of()));
    }

    private boolean isControlPlaneLocal() {
        return transferProcessService != null;
    }
}
