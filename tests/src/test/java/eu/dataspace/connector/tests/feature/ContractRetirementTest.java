package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.LoggingHouseExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.DapsTest;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import io.restassured.response.ValidatableResponse;
import jakarta.json.JsonArray;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static jakarta.json.Json.createArrayBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.STARTED;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.TERMINATED;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class ContractRetirementTest {

    private static final String TRANSFER_TYPE = "HttpData-PULL";

    public static final Supplier<Config> POLICY_MONITOR_PERIOD = () -> ConfigFactory.fromMap(Map.of(
            "edc.policy.monitor.period", "PT2S"
    ));

    abstract class DapsSetup extends MdsTests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("provider", "consumer");

        @RegisterExtension
        @Order(2)
        private static final SovityDapsExtension DAPS_EXTENSION = new SovityDapsExtension();

        @RegisterExtension
        @Order(3)
        private static final LoggingHouseExtension LOGGING_HOUSE = new LoggingHouseExtension();

        @RegisterExtension
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .configurationProvider(LOGGING_HOUSE::getConfiguration)
                .configurationProvider(POLICY_MONITOR_PERIOD);

        @RegisterExtension
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .configurationProvider(LOGGING_HOUSE::getConfiguration);

        protected DapsSetup() {
            super(PROVIDER, CONSUMER, LOGGING_HOUSE);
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

    abstract class DcpSetup extends MdsTests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(3)
        private static final LoggingHouseExtension LOGGING_HOUSE = new LoggingHouseExtension();

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(LOGGING_HOUSE::getConfiguration)
                .configurationProvider(POLICY_MONITOR_PERIOD);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(LOGGING_HOUSE::getConfiguration);

        protected DcpSetup() {
            super(PROVIDER, CONSUMER, LOGGING_HOUSE);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    @DcpTest
    @Nested
    @Disabled("FIXME: enable once the logging house client supports DCP authentication")
    class Dcp extends DcpSetup {
    }

    @DockerTest
    @Nested
    @Disabled("FIXME: enable once the logging house client supports DCP authentication")
    class DcpDocker extends DcpSetup {
    }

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
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "mds", "vanilla_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "mds", "vanilla");

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(POLICY_MONITOR_PERIOD);

        @RegisterExtension
        @Order(3)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER)
                .configurationProvider(POLICY_MONITOR_PERIOD);

        @RegisterExtension
        @Order(4)
        private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        Vanilla(Connector provider, Connector consumer) {
            super(provider, consumer);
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
            IDENTITY_HUB.requestCredentialIssuance(MDS.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(VANILLA.getId(), ISSUER.did().get());
        }
    }

    /**
     * The MDS features that are not in the vanilla EDC: the logging house and the legacy retirement endpoints.
     */
    abstract static class MdsTests extends Tests {

        private final MdsParticipant mdsProvider;
        private final LoggingHouseExtension loggingHouse;

        protected MdsTests(MdsParticipant provider, MdsParticipant consumer, LoggingHouseExtension loggingHouse) {
            super(Connector.of(provider), Connector.of(consumer));
            this.mdsProvider = provider;
            this.loggingHouse = loggingHouse;
        }

        @Test
        void shouldSendRetirementToLoggingHouse() {
            var providerAgreementId = startTransfer().providerAgreementId();

            provider.retireAgreement(providerAgreementId, REASON).statusCode(204);

            loggingHouse.waitForEvent("ContractAgreementRetired");
        }

        @Test
        @SuppressWarnings("deprecation")
        void legacyEndpoints_shouldBeWiredToUpstreamRetirement() {
            var providerAgreementId = startTransfer().providerAgreementId();

            mdsProvider.legacyRetireAgreement(providerAgreementId).statusCode(204);
            mdsProvider.legacyRetireAgreement(providerAgreementId).statusCode(409);

            assertThat(mdsProvider.getContractAgreement(providerAgreementId).getBoolean("retired")).isTrue();
            var retiredEntries = retiredAgreementIds(mdsProvider.legacyQueryRetiredAgreements().statusCode(200));
            assertThat(retiredEntries).contains(providerAgreementId);

            mdsProvider.legacyReactivateAgreement(providerAgreementId).statusCode(204);
            mdsProvider.legacyReactivateAgreement(providerAgreementId).statusCode(404);

            assertThat(mdsProvider.getContractAgreement(providerAgreementId).getBoolean("retired")).isFalse();
            var entriesAfterReactivation = retiredAgreementIds(mdsProvider.legacyQueryRetiredAgreements().statusCode(200));
            assertThat(entriesAfterReactivation).doesNotContain(providerAgreementId);

            mdsProvider.legacyRetireAgreement(UUID.randomUUID().toString()).statusCode(404);
        }

        private List<String> retiredAgreementIds(ValidatableResponse response) {
            // the legacy response is untyped, so its properties are compacted with the "edc" prefix
            return response.extract().body().as(JsonArray.class).stream()
                    .map(it -> it.asJsonObject().getString("edc:agreementId"))
                    .toList();
        }
    }

    abstract static class Tests {

        protected static final String REASON = "a good reason";

        protected final Connector provider;
        protected final Connector consumer;

        protected Tests(Connector provider, Connector consumer) {
            this.provider = provider;
            this.consumer = consumer;
        }

        @Test
        void shouldTerminateRunningTransfers_andPreventNewOnes() {
            var transfer = startTransfer();

            provider.retireAgreement(transfer.providerAgreementId(), REASON).statusCode(204);

            var event = provider.waitForEvent("ContractAgreementRetired");
            assertThat(event.getJsonObject("payload").getString("contractAgreementId")).isEqualTo(transfer.providerAgreementId());

            consumer.awaitTransfer(transfer.consumerTransferProcessId(), TERMINATED);

            var failedTransferId = consumer.startTransfer(provider, transfer.consumerAgreementId(), TRANSFER_TYPE, Map.of(), createArrayBuilder().build());
            consumer.awaitTransfer(failedTransferId, TERMINATED);
        }

        @Test
        void shouldExposeRetirementOnAgreement_andAllowUnretire() {
            var providerAgreementId = startTransfer().providerAgreementId();

            provider.retireAgreement(providerAgreementId, REASON).statusCode(204);
            provider.retireAgreement(providerAgreementId, REASON).statusCode(409);

            var retired = provider.getAgreement(providerAgreementId);
            assertThat(retired.getBoolean("retired")).isTrue();
            assertThat(retired.getString("retirementReason")).isEqualTo(REASON);

            provider.unretireAgreement(providerAgreementId).statusCode(204);
            provider.waitForEvent("ContractAgreementUnretired");

            assertThat(provider.getAgreement(providerAgreementId).getBoolean("retired")).isFalse();
            provider.unretireAgreement(providerAgreementId).statusCode(409);
        }

        @Test
        void shouldFail_whenAgreementDoesNotExist() {
            provider.retireAgreement(UUID.randomUUID().toString(), REASON).statusCode(404);
            provider.unretireAgreement(UUID.randomUUID().toString()).statusCode(404);
        }

        /**
         * Negotiates a contract and starts a pull transfer on it: each side has its own agreement id.
         */
        protected Transfer startTransfer() {
            var assetId = provider.createOffer(Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "https://localhost/any"));
            var consumerAgreementId = consumer.negotiate(provider, assetId);

            var consumerTransferProcessId = consumer.startTransfer(provider, consumerAgreementId, TRANSFER_TYPE, Map.of(), createArrayBuilder().build());
            consumer.awaitTransfer(consumerTransferProcessId, STARTED);

            var providerAgreementId = provider.getTransferAgreementId(provider.correlatedTransferId(consumerTransferProcessId));
            return new Transfer(consumerAgreementId, consumerTransferProcessId, providerAgreementId);
        }

        protected record Transfer(String consumerAgreementId, String consumerTransferProcessId, String providerAgreementId) {
        }
    }

}
