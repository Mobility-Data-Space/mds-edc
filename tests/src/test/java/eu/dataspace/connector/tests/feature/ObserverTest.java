package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.ObserverServerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.tags.DapsTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneDockerTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneTest;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.JsonValue;
import org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class ObserverTest {

    private static final String CALLBACK_AUTH_CODE_ALIAS = "observer-callback-key";
    private static final String CALLBACK_AUTH_CODE = UUID.randomUUID().toString();
    private static final List<String> OBSERVED_EVENTS = List.of(
            "contract.negotiation.finalized", "transfer.process.started", "transfer.process.terminated", "contract.agreement.retired");
    private static final Map<String, Object> HTTP_DATA = Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "http://any");

    abstract class DapsSetup extends MdsObservedTests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("provider", "consumer", "observer");

        @RegisterExtension
        @Order(2)
        private static final SovityDapsExtension DAPS_EXTENSION = new SovityDapsExtension();

        @RegisterExtension
        @Order(2)
        private static final ObserverServerExtension OBSERVER_SERVER = new ObserverServerExtension();

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant OBSERVER = MdsParticipantFactory.hashicorpVault("observer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .bootSecrets(() ->
                        Map.of("observer-api-key", OBSERVER_SERVER.getApiKey()));

        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        protected DapsSetup() {
            super(OBSERVER, PROVIDER, CONSUMER, OBSERVER_SERVER);
        }

    }

    @DapsTest
    @Nested
    class Daps extends DapsSetup {
    }

    @DockerTest
    @Nested
    class DapsDocker extends DapsSetup {
    }

    abstract class DcpSetup extends MdsObservedTests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension(
                "issuer", "wallet", "consumer", "provider", "observer");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION,
                "consumer", "provider", "observer");

        @RegisterExtension
        @Order(2)
        private static final ObserverServerExtension OBSERVER_SERVER = new ObserverServerExtension();

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant OBSERVER = MdsParticipantFactory.hashicorpVaultDcp("observer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .bootSecrets(() ->
                        Map.of("observer-api-key", OBSERVER_SERVER.getApiKey()));

        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        protected DcpSetup() {
            super(OBSERVER, PROVIDER, CONSUMER, OBSERVER_SERVER);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            ISSUER.registerHolder(OBSERVER.getId(), OBSERVER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(OBSERVER.getId(), ISSUER.did().get());
        }
    }

    @DcpTest
    @Nested
    class Dcp extends DcpSetup {
    }

    @DockerTest
    @Nested
    class DcpDocker extends DcpSetup {
    }

    /**
     * DCP control planes without embedded data plane, whose observer runs in their standalone data planes: the data
     * plane receives the control plane events through its callbacks and acts on it through its management API. The
     * observer itself is a connector with embedded data plane, that serves the observer dataset.
     */
    abstract class DcpStandaloneDataPlaneSetup extends MdsObservedTests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension(
                "issuer", "wallet", "consumer", "provider", "observer", "provider_dataplane", "consumer_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION,
                "consumer", "provider", "observer");

        @RegisterExtension
        @Order(2)
        private static final ObserverServerExtension OBSERVER_SERVER = new ObserverServerExtension();

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant OBSERVER = MdsParticipantFactory.hashicorpVaultDcp("observer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .bootSecrets(() ->
                        Map.of("observer-api-key", OBSERVER_SERVER.getApiKey()));

        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        private static final MdsDataPlane PROVIDER_DATA_PLANE = new MdsDataPlane("provider_dataplane", PROVIDER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        private static final MdsDataPlane CONSUMER_DATA_PLANE = new MdsDataPlane("consumer_dataplane", CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        protected DcpStandaloneDataPlaneSetup() {
            super(OBSERVER, PROVIDER, CONSUMER, OBSERVER_SERVER);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            ISSUER.registerHolder(OBSERVER.getId(), OBSERVER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(OBSERVER.getId(), ISSUER.did().get());
        }

        /**
         * The control plane sends the events to its data plane through a static callback, the data plane runs the
         * observer: it boots after the control plane, as it registers itself on it.
         */
        @Override
        protected void configureObserverAndStart(MdsParticipant participant, String observerDatasetId) {
            var dataPlane = dataPlaneOf(participant);
            // control plane and data plane share the vault folder
            VAULT_EXTENSION.storeSecret(participant.getName(), CALLBACK_AUTH_CODE_ALIAS, CALLBACK_AUTH_CODE);

            participant
                    .configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                            "edc.callback.observer.uri", dataPlane.getApiEndpoint() + "/observer/events",
                            "edc.callback.observer.events", String.join(",", OBSERVED_EVENTS),
                            "edc.callback.observer.transactional", "true",
                            "edc.callback.observer.auth.key", "X-Api-Key",
                            "edc.callback.observer.auth.codeid", CALLBACK_AUTH_CODE_ALIAS
                    )))
                    .boot(RuntimeType.of(getClass()));

            startDataPlaneObserver(dataPlane, observerConfiguration(observerDatasetId));
        }

        @Override
        protected void shutdown(MdsParticipant participant) {
            dataPlaneOf(participant).shutdown();
            participant.shutdown();
        }

        private MdsDataPlane dataPlaneOf(MdsParticipant participant) {
            return participant == PROVIDER ? PROVIDER_DATA_PLANE : CONSUMER_DATA_PLANE;
        }
    }

    @DataPlaneStandaloneTest
    @Nested
    class DcpStandaloneDataPlane extends DcpStandaloneDataPlaneSetup {
    }

    @DataPlaneStandaloneDockerTest
    @Nested
    class DcpStandaloneDataPlaneDocker extends DcpStandaloneDataPlaneSetup {
    }

    /**
     * The vanilla control plane, without embedded data plane, has no observer: it runs in its standalone data plane,
     * that receives the control plane events through a callback of the participant context and acts on it through
     * the Management API v5, authorized by tokens exchanged as with jwtlet. The MDS connector is observed too.
     */
    @VanillaEdcTest
    @Nested
    @ParameterizedClass(name = "{0} provider, {1} consumer")
    @MethodSource("directions")
    class Vanilla extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension(
                "issuer", "wallet", "mds", "observer", "vanilla_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION,
                "mds", "vanilla", "observer");

        @RegisterExtension
        @Order(2)
        private static final ObserverServerExtension OBSERVER_SERVER = new ObserverServerExtension();

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant OBSERVER = MdsParticipantFactory.hashicorpVaultDcp("observer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .bootSecrets(() ->
                        Map.of("observer-api-key", OBSERVER_SERVER.getApiKey()));

        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER)
                .callback(() -> createObjectBuilder()
                        // the data plane is declared after the control plane it registers on
                        .add("uri", Vanilla.VANILLA_DATA_PLANE.getApiEndpoint() + "/observer/events")
                        .add("events", createArrayBuilder(OBSERVED_EVENTS))
                        .add("transactional", true)
                        .add("authKey", "X-Api-Key")
                        .add("authCodeId", CALLBACK_AUTH_CODE_ALIAS)
                        .build());

        private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        Vanilla(Connector provider, Connector consumer) {
            super(OBSERVER, provider, consumer, OBSERVER_SERVER);
        }

        static Stream<Arguments> directions() {
            var mds = Connector.of(MDS);
            var vanilla = Connector.of(VANILLA);
            return Stream.of(arguments(vanilla, mds), arguments(mds, vanilla));
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(MDS.getId(), MDS.getName());
            ISSUER.registerHolder(VANILLA.getId(), VANILLA.getName());
            ISSUER.registerHolder(OBSERVER.getId(), OBSERVER.getName());
            IDENTITY_HUB.requestCredentialIssuance(MDS.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(VANILLA.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(OBSERVER.getId(), ISSUER.did().get());
            // control plane and data plane share the vault folder
            VANILLA.storeSecret(CALLBACK_AUTH_CODE_ALIAS, CALLBACK_AUTH_CODE);
        }

        @Override
        protected void startObserved(String observerDatasetId) {
            MDS.configurationProvider(() -> observerConfiguration(observerDatasetId))
                    .boot(RuntimeType.of(getClass()));
            startDataPlaneObserver(VANILLA_DATA_PLANE, observerConfiguration(observerDatasetId, DEFAULT_PROFILE_ID));
        }

        @Override
        protected void stopObserved() {
            VANILLA_DATA_PLANE.shutdown();
            MDS.shutdown();
        }
    }

    /**
     * Observed MDS connectors, booted by each test with the observer configuration.
     */
    abstract static class MdsObservedTests extends Tests {

        private final MdsParticipant mdsProvider;
        private final MdsParticipant mdsConsumer;

        protected MdsObservedTests(MdsParticipant observer, MdsParticipant provider, MdsParticipant consumer, ObserverServerExtension observerServer) {
            super(observer, Connector.of(provider), Connector.of(consumer), observerServer);
            this.mdsProvider = provider;
            this.mdsConsumer = consumer;
        }

        @Override
        protected void startObserved(String observerDatasetId) {
            configureObserverAndStart(mdsProvider, observerDatasetId);
            configureObserverAndStart(mdsConsumer, observerDatasetId);
        }

        @Override
        protected void stopObserved() {
            shutdown(mdsProvider);
            shutdown(mdsConsumer);
        }

        /**
         * Boots the participant, with the observer on the observer dataset.
         */
        protected void configureObserverAndStart(MdsParticipant participant, String observerDatasetId) {
            participant
                    .configurationProvider(() -> observerConfiguration(observerDatasetId))
                    .boot(RuntimeType.of(getClass()));
        }

        protected void shutdown(MdsParticipant participant) {
            participant.shutdown();
        }
    }

    abstract static class Tests {

        private final MdsParticipant observer;
        private final Connector provider;
        private final Connector consumer;
        private final ObserverServerExtension observerServer;
        private final Duration timeout = Duration.ofSeconds(10);

        protected Tests(MdsParticipant observer, Connector provider, Connector consumer, ObserverServerExtension observerServer) {
            this.observer = observer;
            this.consumer = consumer;
            this.provider = provider;
            this.observerServer = observerServer;
        }

        /**
         * Boots the provider and the consumer, observed by the observer on the observer dataset.
         */
        protected abstract void startObserved(String observerDatasetId);

        protected abstract void stopObserved();

        /**
         * Provider and consumer are booted by each test, with its own observer configuration: shut them down even when
         * the test fails, or the next tests could not bind their ports.
         */
        @AfterEach
        void tearDown() {
            observerServer.simulateUp();
            stopObserved();
        }

        @Test
        void shouldStartObserverNegotiationAtStartup() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            startObserved(observerDatasetId);

            // the observer keeps the negotiations of the previous tests: look for the one on this test's dataset
            await().atMost(timeout).untilAsserted(() -> {
                var contractNegotiations = observer.getContractNegotiationsWith(provider.counterParty().getId());

                assertThat(contractNegotiations).extracting(JsonValue::asJsonObject).anySatisfy(negotiation -> {
                    assertThat(negotiation.getString("state")).isEqualTo(ContractNegotiationStates.FINALIZED.name());

                    var transferProcesses = observer.getTransferProcessesOnAgreement(negotiation.getString("contractAgreementId"));
                    assertThat(transferProcesses).hasSize(1).first().extracting(JsonValue::asJsonObject).satisfies(transfer -> {
                        assertThat(transfer.getString("assetId")).isEqualTo(observerDatasetId);
                        assertThat(transfer.getString("state")).isEqualTo(TransferProcessStates.STARTED.name());
                    });
                });
            });

            var assetId = provider.createOffer(HTTP_DATA);

            var consumerTransferProcessId = consumer.requestAsset(provider, assetId, "HttpData-PULL", Map.of(), createArrayBuilder().build());

            consumer.awaitTransfer(consumerTransferProcessId, TransferProcessStates.STARTED);

            var providerId = provider.counterParty().getId();
            var consumerId = consumer.counterParty().getId();
            observerServer.waitForEvent(providerId, "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(consumerId, "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(providerId, "org.eclipse.edc.TransferProcessStarted");
            observerServer.waitForEvent(consumerId, "org.eclipse.edc.TransferProcessStarted");

            // agreement ids differ between consumer and provider: retire the provider's one
            var agreementId = provider.getTransferAgreementId(provider.correlatedTransferId(consumerTransferProcessId));

            provider.retireAgreement(agreementId, "a good reason").statusCode(204);

            observerServer.waitForEvent(providerId, "eu.dataspace.mds.ContractAgreementRetired");
        }

        @Test
        void shouldRetryEventDispatch_whenObserverIsTemporarilyDown() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            startObserved(observerDatasetId);

            await().atMost(timeout).untilAsserted(() -> {
                var transferProcesses = observer.getTransferProcessesOnAsset(observerDatasetId);
                assertThat(transferProcesses).hasSizeGreaterThan(0).last().extracting(JsonValue::asJsonObject).satisfies(transfer ->
                        assertThat(transfer.getString("state")).isEqualTo(TransferProcessStates.STARTED.name())
                );
            });

            observerServer.clearEvents();
            observerServer.simulateDown();

            var assetId = provider.createOffer(HTTP_DATA);
            consumer.requestAsset(provider, assetId, "HttpData-PULL", Map.of(), createArrayBuilder().build());

            // give a moment for the failed dispatch to be stored, then assert it was NOT received
            await().pollDelay(500, TimeUnit.MILLISECONDS).atMost(timeout).untilAsserted(() ->
                    assertThat(observerServer.receivedEvents()).doesNotContain("org.eclipse.edc.ContractNegotiationFinalized")
            );

            observerServer.simulateUp();

            observerServer.waitForEvent(provider.counterParty().getId(), "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(provider.counterParty().getId(), "org.eclipse.edc.TransferProcessStarted");
        }

        @Test
        void shouldReinitiateObserverNegotiation_whenTransferGetsTerminated() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            startObserved(observerDatasetId);

            await().atMost(timeout).untilAsserted(() -> {
                var transferProcesses = observer.getTransferProcessesOnAsset(observerDatasetId);
                assertThat(transferProcesses).hasSizeGreaterThan(0).last().extracting(JsonValue::asJsonObject).satisfies(transfer ->
                        assertThat(transfer.getString("state")).isEqualTo(TransferProcessStates.STARTED.name())
                );
            });

            // observer terminates transfer, for any reason
            var observerTransferProcesses = observer.getTransferProcessesOnAsset(observerDatasetId);
            assertThat(observerTransferProcesses).hasSizeGreaterThan(0);
            var observerTransferProcessCount = observerTransferProcesses.size();
            var observerTransferProcessId = observerTransferProcesses.get(0).asJsonObject().getString("@id");
            observer.terminateTransfer(observerTransferProcessId);

            observer.awaitTransferToBeInState(observerTransferProcessId, TransferProcessStates.TERMINATED);

            // wait to find another observer negotiation & transfer on provider
            await().untilAsserted(() -> {
                assertThat(observer.getTransferProcessesOnAsset(observerDatasetId)).hasSize(observerTransferProcessCount + 1);
            });

            // events are flowing again
            var assetId = provider.createOffer(HTTP_DATA);

            consumer.requestAsset(provider, assetId, "HttpData-PULL", Map.of(), createArrayBuilder().build());

            observerServer.waitForEvent(provider.counterParty().getId(), "org.eclipse.edc.ContractNegotiationFinalized");
        }

        /**
         * The observer dataset, offered with a {@code use} permission: the Management API v5 rejects the contract
         * requests on an offer with no rule.
         */
        private String offerObserverDataset() {
            return Connector.of(observer).createOffer(Map.of(
                    "type", "HttpData",
                    "baseUrl", observerServer.getBaseUrl() + "/api/v1/events",
                    "method", "POST",
                    "proxyBody", "true",
                    "authKey", "X-Api-Key",
                    "secretName", "observer-api-key"
            ));
        }

        /**
         * Boots the standalone data plane of an observed control plane, whose observer receives the control plane
         * events through the callback authenticated by the shared key.
         */
        protected void startDataPlaneObserver(MdsDataPlane dataPlane, Config observerConfiguration) {
            dataPlane
                    .configurationProvider(() -> observerConfiguration)
                    .configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                            "edc.mds.observer.callback.auth.code.alias", CALLBACK_AUTH_CODE_ALIAS
                    )))
                    .boot(RuntimeType.of(getClass()));
        }

        protected Config observerConfiguration(String observerDatasetId) {
            return observerConfiguration(observerDatasetId, "dataspace-protocol-http:2025-1");
        }

        /**
         * The observer settings, with the profile of the management API the observer calls: the DSP protocol for the
         * v4 one, the dataspace profile id for the v5 one.
         */
        protected Config observerConfiguration(String observerDatasetId, String profile) {
            return ConfigFactory.fromMap(Map.of(
                    "edc.mds.observer.id", observer.getId(),
                    "edc.mds.observer.url", observer.getProtocolUrl(),
                    "edc.mds.observer.dataset.id", observerDatasetId,
                    "edc.mds.observer.profile", profile,
                    "edc.mds.observer.transfer.profile", "HttpData-PULL",
                    "edc.mds.observer.retry.interval", "PT1S"
            ));
        }

    }
}
