package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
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

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

public class ObserverTest {

    abstract class DapsSetup extends Tests {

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

    abstract class DcpSetup extends Tests {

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
    abstract class DcpStandaloneDataPlaneSetup extends Tests {

        private static final String CALLBACK_AUTH_CODE_ALIAS = "observer-callback-key";
        private static final String CALLBACK_AUTH_CODE = UUID.randomUUID().toString();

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
                            "edc.callback.observer.events", "contract.negotiation.finalized,transfer.process.started,transfer.process.terminated,contract.agreement.retired",
                            "edc.callback.observer.transactional", "true",
                            "edc.callback.observer.auth.key", "X-Api-Key",
                            "edc.callback.observer.auth.codeid", CALLBACK_AUTH_CODE_ALIAS
                    )))
                    .boot(RuntimeType.of(getClass()));

            dataPlane
                    .configurationProvider(() -> observerConfiguration(observerDatasetId))
                    .configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                            "edc.mds.observer.callback.auth.code.alias", CALLBACK_AUTH_CODE_ALIAS
                    )))
                    .boot(RuntimeType.of(getClass()));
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

    abstract static class Tests {

        private final MdsParticipant observer;
        private final MdsParticipant provider;
        private final MdsParticipant consumer;
        private final ObserverServerExtension observerServer;
        private final Duration timeout = Duration.ofSeconds(10);

        public Tests(MdsParticipant observer, MdsParticipant provider, MdsParticipant consumer, ObserverServerExtension observerServer) {
            this.observer = observer;
            this.consumer = consumer;
            this.provider = provider;
            this.observerServer = observerServer;
        }

        /**
         * Provider and consumer are booted by each test, with its own observer configuration: shut them down even when
         * the test fails, or the next tests could not bind their ports.
         */
        @AfterEach
        void tearDown() {
            observerServer.simulateUp();
            shutdown(provider);
            shutdown(consumer);
        }

        @Test
        void shouldStartObserverNegotiationAtStartup() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            configureObserverAndStart(provider, observerDatasetId);
            configureObserverAndStart(consumer, observerDatasetId);

            await().atMost(timeout).untilAsserted(() -> {
                var contractNegotiations = provider.getContractNegotiationsWith(observer.getId());

                assertThat(contractNegotiations).hasSizeGreaterThan(0).last().extracting(JsonValue::asJsonObject).satisfies(negotiation -> {
                    assertThat(negotiation.getString("state")).isEqualTo(ContractNegotiationStates.FINALIZED.name());

                    var transferProcesses = provider.getTransferProcessesOnAgreement(negotiation.getString("contractAgreementId"));
                    assertThat(transferProcesses).hasSize(1).last().extracting(JsonValue::asJsonObject).satisfies(transfer -> {
                        assertThat(transfer.getString("state")).isEqualTo(TransferProcessStates.STARTED.name());
                    });
                });
            });

            var assetId = provider.createOffer(Map.of(
                    "type", "HttpData",
                    "baseUrl", "http://any"
            ));

            var consumerTransferProcessId = consumer.requestAssetFrom(assetId, provider)
                    .withTransferType("HttpData-PULL")
                    .execute();

            consumer.awaitTransferToBeInState(consumerTransferProcessId, TransferProcessStates.STARTED);

            observerServer.waitForEvent(provider.getId(), "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(consumer.getId(), "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(provider.getId(), "org.eclipse.edc.TransferProcessStarted");
            observerServer.waitForEvent(consumer.getId(), "org.eclipse.edc.TransferProcessStarted");

            // agreement ids differ between consumer and provider: retire the provider's one
            var agreementId = provider.getTransferProcesses().stream()
                    .map(JsonValue::asJsonObject)
                    .filter(it -> it.getString("correlationId").equals(consumerTransferProcessId))
                    .findFirst().orElseThrow()
                    .getString("contractId");

            provider.retireAgreement(agreementId, "a good reason").statusCode(204);

            observerServer.waitForEvent(provider.getId(), "eu.dataspace.mds.ContractAgreementRetired");
        }

        @Test
        void shouldRetryEventDispatch_whenObserverIsTemporarilyDown() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            configureObserverAndStart(provider, observerDatasetId);
            configureObserverAndStart(consumer, observerDatasetId);

            await().atMost(timeout).untilAsserted(() -> {
                var transferProcesses = observer.getTransferProcessesOnAsset(observerDatasetId);
                assertThat(transferProcesses).hasSizeGreaterThan(0).last().extracting(JsonValue::asJsonObject).satisfies(transfer ->
                        assertThat(transfer.getString("state")).isEqualTo(TransferProcessStates.STARTED.name())
                );
            });

            observerServer.clearEvents();
            observerServer.simulateDown();

            var assetId = provider.createOffer(Map.of("type", "HttpData", "baseUrl", "http://any"));
            consumer.requestAssetFrom(assetId, provider).withTransferType("HttpData-PULL").execute();

            // give a moment for the failed dispatch to be stored, then assert it was NOT received
            await().pollDelay(500, TimeUnit.MILLISECONDS).atMost(timeout).untilAsserted(() ->
                    assertThat(observerServer.receivedEvents()).doesNotContain("org.eclipse.edc.ContractNegotiationFinalized")
            );

            observerServer.simulateUp();

            observerServer.waitForEvent(provider.getId(), "org.eclipse.edc.ContractNegotiationFinalized");
            observerServer.waitForEvent(provider.getId(), "org.eclipse.edc.TransferProcessStarted");
        }

        @Test
        void shouldReinitiateObserverNegotiation_whenTransferGetsTerminated() {
            observerServer.clearEvents();
            var observerDatasetId = offerObserverDataset();

            configureObserverAndStart(provider, observerDatasetId);
            configureObserverAndStart(consumer, observerDatasetId);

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
            var assetId = provider.createOffer(Map.of(
                    "type", "HttpData",
                    "baseUrl", "http://any"
            ));

            consumer.requestAssetFrom(assetId, provider)
                    .withTransferType("HttpData-PULL")
                    .execute();

            observerServer.waitForEvent(provider.getId(), "org.eclipse.edc.ContractNegotiationFinalized");
        }

        private String offerObserverDataset() {
            return observer.createOffer(Map.of(
                    "type", "HttpData",
                    "baseUrl", observerServer.getBaseUrl() + "/api/v1/events",
                    "method", "POST",
                    "proxyBody", "true",
                    "authKey", "X-Api-Key",
                    "secretName", "observer-api-key"
            ));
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

        protected Config observerConfiguration(String observerDatasetId) {
            return ConfigFactory.fromMap(Map.of(
                    "edc.mds.observer.id", observer.getId(),
                    "edc.mds.observer.url", observer.getProtocolUrl(),
                    "edc.mds.observer.dataset.id", observerDatasetId,
                    "edc.mds.observer.profile", "dataspace-protocol-http:2025-1",
                    "edc.mds.observer.transfer.profile", "HttpData-PULL",
                    "edc.mds.observer.retry.interval", "PT1S"
            ));
        }

    }
}
