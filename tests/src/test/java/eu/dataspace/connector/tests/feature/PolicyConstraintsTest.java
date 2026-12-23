package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.Connector.Constraint;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static io.restassured.http.ContentType.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.TERMINATED;
import static org.eclipse.edc.junit.testfixtures.TestUtils.findBuildRoot;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The MDS policy constraints, as evaluated by a provider on the contract requests of a consumer that presents its MDS
 * credentials through DCP: an MDS connector evaluates them with its policy functions, a vanilla EDC control plane with
 * the CEL expressions of the {@link #CEL_EXPRESSIONS_DOCUMENTATION documentation}.
 * <p>
 * Each participant holds an MDS MembershipCredential and a GroupMembershipCredential listing the {@link #GROUPS}.
 */
public class PolicyConstraintsTest {

    private static final Path CEL_EXPRESSIONS_DOCUMENTATION = findBuildRoot().toPath().resolve("docs/deployment/mds_cel_expressions.md");
    private static final Pattern JSON_BLOCK = Pattern.compile("```json\\n(.*?)```", Pattern.DOTALL);
    private static final String GROUPS = "parking-operators,transit-authorities";
    private static final String POLICY_NAMESPACE = "https://w3id.org/mobility-dataspace/2026/1/policy/";
    private static final String MEMBERSHIP = POLICY_NAMESPACE + "Membership";
    private static final String PARTICIPANT_ID = POLICY_NAMESPACE + "ParticipantId";
    private static final String GROUP = POLICY_NAMESPACE + "Group";
    private static final String EVALUATION_TIME = POLICY_NAMESPACE + "EvaluationTime";
    private static final String ANOTHER_PARTICIPANT = "did:web:another";
    private static final Map<String, Object> HTTP_DATA = Map.of(EDC_NAMESPACE + "type", "HttpData", EDC_NAMESPACE + "baseUrl", "http://any");

    abstract class DcpSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "provider", "consumer");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "provider", "consumer");

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(3)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        protected DcpSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER));
        }

        @BeforeAll
        static void setUp() {
            issueCredentials(ISSUER, IDENTITY_HUB, Map.of(PROVIDER.getId(), PROVIDER.getName(), CONSUMER.getId(), CONSUMER.getName()));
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
     * control plane evaluates the MDS constraints with the CEL expressions of the documentation, registered as an
     * operator would.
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
        static void setUp() throws IOException {
            issueCredentials(ISSUER, IDENTITY_HUB, Map.of(MDS.getId(), MDS.getName(), VANILLA.getId(), VANILLA.getName()));
            celExpressions().forEach(expression -> VANILLA.client().baseManagementRequest(null)
                    .contentType(JSON)
                    .body(expression.toString())
                    .post("/v5/celexpressions")
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200));
        }

        /**
         * The CEL expressions of the documentation, as an operator would register them.
         */
        private static List<JsonObject> celExpressions() throws IOException {
            var expressions = JSON_BLOCK.matcher(Files.readString(CEL_EXPRESSIONS_DOCUMENTATION)).results()
                    .map(match -> Json.createReader(new StringReader(match.group(1))).readObject())
                    .filter(block -> "CelExpression".equals(block.getString("@type", null)))
                    .toList();
            assertThat(expressions).as("CEL expressions in %s", CEL_EXPRESSIONS_DOCUMENTATION).isNotEmpty();
            return expressions;
        }
    }

    /**
     * Registers the participants as holders that belong to the {@link #GROUPS}, and issues them their MDS
     * MembershipCredential and GroupMembershipCredential.
     *
     * @param participants the names of the participants, by DID
     */
    private static void issueCredentials(IssuerExtension issuer, Wallet wallet, Map<String, String> participants) {
        issuer.registerAttestationAndCredentialDefinition();
        participants.forEach((did, name) -> {
            issuer.registerHolder(did, name, GROUPS);
            wallet.requestCredentialIssuance(did, issuer.did().get());
            wallet.requestGroupMembershipCredentialIssuance(did, issuer.did().get());
        });
    }

    abstract static class Tests {

        private final Connector provider;
        private final Connector consumer;

        protected Tests(Connector provider, Connector consumer) {
            this.provider = provider;
            this.consumer = consumer;
        }

        /**
         * The constraints, as functions of the consumer id, and whether the consumer satisfies them.
         */
        static Stream<Arguments> constraints() {
            var future = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
            var past = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
            return Stream.of(
                    constraint("Membership eq active", consumerId -> new Constraint(MEMBERSHIP, "eq", "active"), true),
                    constraint("Membership eq active, compact term", consumerId -> new Constraint("Membership", "eq", "active"), true),
                    constraint("ParticipantId eq consumer", consumerId -> new Constraint(PARTICIPANT_ID, "eq", consumerId), true),
                    constraint("ParticipantId eq another", consumerId -> new Constraint(PARTICIPANT_ID, "eq", ANOTHER_PARTICIPANT), false),
                    constraint("ParticipantId eq another, compact term", consumerId -> new Constraint("ParticipantId", "eq", ANOTHER_PARTICIPANT), false),
                    constraint("ParticipantId isAnyOf [another, consumer]", consumerId -> new Constraint(PARTICIPANT_ID, "isAnyOf", List.of(ANOTHER_PARTICIPANT, consumerId)), true),
                    constraint("ParticipantId neq consumer", consumerId -> new Constraint(PARTICIPANT_ID, "neq", consumerId), false),
                    constraint("ParticipantId isNoneOf [another]", consumerId -> new Constraint(PARTICIPANT_ID, "isNoneOf", List.of(ANOTHER_PARTICIPANT)), true),
                    constraint("Group eq parking-operators", consumerId -> new Constraint(GROUP, "eq", "parking-operators"), true),
                    constraint("Group eq car-rentals", consumerId -> new Constraint(GROUP, "eq", "car-rentals"), false),
                    constraint("Group isAnyOf [car-rentals, transit-authorities]", consumerId -> new Constraint(GROUP, "isAnyOf", List.of("car-rentals", "transit-authorities")), true),
                    constraint("Group isAllOf [parking-operators, transit-authorities]", consumerId -> new Constraint(GROUP, "isAllOf", List.of("parking-operators", "transit-authorities")), true),
                    constraint("Group isAllOf [parking-operators, car-rentals]", consumerId -> new Constraint(GROUP, "isAllOf", List.of("parking-operators", "car-rentals")), false),
                    constraint("EvaluationTime lt tomorrow", consumerId -> new Constraint(EVALUATION_TIME, "lt", future), true),
                    constraint("EvaluationTime lt yesterday", consumerId -> new Constraint(EVALUATION_TIME, "lt", past), false),
                    constraint("EvaluationTime gt yesterday", consumerId -> new Constraint(EVALUATION_TIME, "gt", past), true),
                    constraint("EvaluationTime lt tomorrow, compact term", consumerId -> new Constraint("EvaluationTime", "lt", future), true)
            );
        }

        private static Arguments constraint(String name, Function<String, Constraint> constraint, boolean satisfied) {
            return arguments(name, constraint, satisfied);
        }

        /**
         * The provider offers an asset under the constraint in its contract policy: the negotiation is finalized when
         * the consumer satisfies it, terminated otherwise.
         */
        @ParameterizedTest(name = "{0}")
        @MethodSource("constraints")
        void shouldEvaluateConstraintOnContractRequest(String name, Function<String, Constraint> constraint, boolean satisfied) {
            var assetId = provider.createOffer(HTTP_DATA, List.of(constraint.apply(consumer.counterParty().getId())));

            var negotiationId = consumer.initiateNegotiation(provider, assetId);

            var expectedState = satisfied ? FINALIZED : TERMINATED;
            await().untilAsserted(() -> assertThat(consumer.getNegotiationState(negotiationId)).isEqualTo(expectedState.name()));
        }
    }
}
