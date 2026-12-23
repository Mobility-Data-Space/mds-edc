package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.DapsTest;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import org.eclipse.edc.connector.controlplane.test.system.utils.client.api.model.CelExpressionDto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.policy.ApprovalContractNegotiationPolicyContext.APPROVAL_SCOPE;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.REQUESTED;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.TERMINATED;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.noConstraintPolicy;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class ContractNegotiationManualApprovalTest {

    private static final String MDS_MANUAL_APPROVAL = "https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval";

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
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        protected DapsSetup() {
            super(PROVIDER, CONSUMER);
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
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        protected DcpSetup() {
            super(PROVIDER, CONSUMER);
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
    class Dcp extends DcpSetup {
    }

    @DockerTest
    @Nested
    class DcpDocker extends DcpSetup {
    }

    /**
     * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}), in both roles. The vanilla
     * control plane requires the manual approval of the negotiations on an MDS ManualApproval constraint through a
     * CEL expression that never holds in the approval scope, as an operator would register it.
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
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "mds");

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
        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER);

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

            VANILLA.client().expressions().createExpression(new CelExpressionDto(MDS_MANUAL_APPROVAL, "false",
                    Set.of(APPROVAL_SCOPE), "the negotiation requires a manual approval"));
        }
    }

    /**
     * The scenarios between MDS connectors, with the ones on the MDS legacy features.
     */
    abstract static class MdsTests extends Tests {

        private final MdsParticipant provider;
        private final MdsParticipant consumer;

        protected MdsTests(MdsParticipant provider, MdsParticipant consumer) {
            super(Connector.of(provider), Connector.of(consumer));
            this.provider = provider;
            this.consumer = consumer;
        }

        @Test
        @Deprecated
        void shouldManuallyApproveNegotiation_whenContractDefinitionHasManualApprovalProperty() {
            var assetId = UUID.randomUUID().toString();
            provider.createAsset(assetId, emptyMap(), Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "http://localhost/any"));
            var noConstraintPolicyId = provider.createPolicyDefinition(noConstraintPolicy());
            provider.createContractDefinitionWithManualApproval(assetId, noConstraintPolicyId);
            var consumerContractNegotiationId = consumer.initContractNegotiation(provider, assetId);

            await().untilAsserted(() -> assertThat(consumer.getContractNegotiationState(consumerContractNegotiationId)).isEqualTo(REQUESTED.name()));
            var providerNegotiationId = consumer.getContractNegotiation(consumerContractNegotiationId).getString("correlationId");
            await().until(() -> provider.getPendingNegotiation(providerNegotiationId), Objects::nonNull);

            provider.approveNegotiation(providerNegotiationId).statusCode(204);

            await().untilAsserted(() -> assertThat(consumer.getContractNegotiationState(consumerContractNegotiationId)).isEqualTo(FINALIZED.name()));
        }
    }

    abstract static class Tests {

        private final Connector provider;
        private final Connector consumer;

        protected Tests(Connector provider, Connector consumer) {
            this.provider = provider;
            this.consumer = consumer;
        }

        @Test
        void shouldPublishManualApprovalRequirementInCatalog() {
            var assetId = createOfferWithManualApproval();

            var dataset = consumer.getDataset(provider, assetId);

            assertThat(dataset).contains(MDS_MANUAL_APPROVAL);
        }

        @Test
        void shouldManuallyApproveNegotiation() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            var providerNegotiationId = awaitPendingOnProvider(consumerNegotiationId);

            provider.approveNegotiation(providerNegotiationId).statusCode(204);

            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(FINALIZED.name()));
        }

        @Test
        void shouldManuallyRejectNegotiation() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            var providerNegotiationId = awaitPendingOnProvider(consumerNegotiationId);

            provider.rejectNegotiation(providerNegotiationId).statusCode(204);

            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(TERMINATED.name()));
        }

        @Test
        void shouldManuallyApproveNegotiationWithEvents() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            var contractNegotiationRequested = provider.waitForEvent("ContractNegotiationRequested");
            var providerNegotiationId = contractNegotiationRequested.getJsonObject("payload").getString("contractNegotiationId");

            consumer.waitForEvent("ContractNegotiationRequested");
            await().untilAsserted(() -> provider.approveNegotiation(providerNegotiationId).statusCode(204));

            provider.waitForEvent("ContractNegotiationApproved");
            var contractNegotiationFinalized = consumer.waitForEvent("ContractNegotiationFinalized");

            assertThat(contractNegotiationFinalized.getJsonObject("payload").getString("contractNegotiationId")).isEqualTo(consumerNegotiationId);
            // the callbacks are transactional: the event is sent before the new state is committed
            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(FINALIZED.name()));
        }

        @Test
        void shouldManuallyRejectNegotiationWithEvents() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            var contractNegotiationRequested = provider.waitForEvent("ContractNegotiationRequested");
            var providerNegotiationId = contractNegotiationRequested.getJsonObject("payload").getString("contractNegotiationId");

            consumer.waitForEvent("ContractNegotiationRequested");
            await().untilAsserted(() -> provider.rejectNegotiation(providerNegotiationId).statusCode(204));

            provider.waitForEvent("ContractNegotiationRejected");
            var contractNegotiationTerminated = consumer.waitForEvent("ContractNegotiationTerminated");

            assertThat(contractNegotiationTerminated.getJsonObject("payload").getString("contractNegotiationId")).isEqualTo(consumerNegotiationId);
            // the callbacks are transactional: the event is sent before the new state is committed
            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(TERMINATED.name()));
        }

        @Test
        void shouldReturnConflict_whenApprovalOnConsumerSide() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(REQUESTED.name()));

            consumer.approveNegotiation(consumerNegotiationId).statusCode(409);
        }

        @Test
        void shouldReturnConflict_whenRejectionOnConsumerSide() {
            var assetId = createOfferWithManualApproval();
            var consumerNegotiationId = consumer.initiateNegotiation(provider, assetId);

            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(REQUESTED.name()));

            consumer.rejectNegotiation(consumerNegotiationId).statusCode(409);
        }

        /**
         * Waits for the provider negotiation to wait for the manual approval, returning its id.
         */
        private String awaitPendingOnProvider(String consumerNegotiationId) {
            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(consumerNegotiationId)).isEqualTo(REQUESTED.name()));

            var providerNegotiationId = await().ignoreExceptions().until(() -> provider.correlatedNegotiationId(consumerNegotiationId), Objects::nonNull);
            await().untilAsserted(() -> assertThat(provider.isNegotiationPending(providerNegotiationId)).isTrue());
            assertThat(provider.getNegotiationState(providerNegotiationId)).isEqualTo(REQUESTED.name());
            return providerNegotiationId;
        }

        private String createOfferWithManualApproval() {
            return provider.createOffer(
                    Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "http://localhost/any"),
                    List.of(new Connector.Constraint(MDS_MANUAL_APPROVAL, "eq", "true")));
        }
    }
}
