package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.MdsParticipant;
import org.eclipse.edc.connector.controlplane.catalog.spi.policy.CatalogPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ApprovalContractNegotiationPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ContractNegotiationPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.TransferProcessPolicyContext;
import org.eclipse.edc.connector.controlplane.services.spi.policydefinition.PolicyDefinitionService;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.CredentialSubject;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.Issuer;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.VerifiableCredential;
import org.eclipse.edc.junit.extensions.EmbeddedRuntime;
import org.eclipse.edc.junit.extensions.RuntimeExtension;
import org.eclipse.edc.junit.extensions.RuntimePerClassExtension;
import org.eclipse.edc.participant.spi.ParticipantAgent;
import org.eclipse.edc.policy.engine.spi.PolicyContext;
import org.eclipse.edc.policy.engine.spi.PolicyEngine;
import org.eclipse.edc.policy.model.Action;
import org.eclipse.edc.policy.model.AtomicConstraint;
import org.eclipse.edc.policy.model.LiteralExpression;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.jsonld.spi.PropertyAndTypeNames.ODRL_USE_ACTION_ATTRIBUTE;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class PoliciesTest {

    private static final String MDS_MEMBERSHIP = "https://w3id.org/mobility-dataspace/2026/1/policy/Membership";
    private static final String MDS_PARTICIPANT_ID = "https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId";
    private static final String MDS_GROUP = "https://w3id.org/mobility-dataspace/2026/1/policy/Group";
    private static final String MDS_EVALUATION_TIME = "https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime";
    private static final String MDS_MANUAL_APPROVAL = "https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval";

    private static final MdsParticipant RUNTIME = MdsParticipant.Builder.newInstance()
            .id("runtime").name("runtime")
            .build();

    @RegisterExtension
    private static final RuntimeExtension RUNTIME_EXTENSION = new RuntimePerClassExtension(
            new EmbeddedRuntime("runtime", ":launchers:connector-inmemory")
                    .configurationProvider(RUNTIME::getConfiguration))
            .registerSystemExtension(ServiceExtension.class, RUNTIME.seedVaultKeys());

    @Test
    void alwaysTrue_shouldProvideAlwaysTruePolicy() {
        var policyDefinitionService = RUNTIME_EXTENSION.getService(PolicyDefinitionService.class);

        var alwaysTruePolicy = policyDefinitionService.findById(RUNTIME.getId(), "always-true");

        assertThat(alwaysTruePolicy).isNotNull();
    }

    @Test
    void alwaysTrue_shouldEvaluatePolicy() {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .build()
                )
                .build();

        var evaluated = policyEngine.evaluate(policy, new CatalogPolicyContext(null, new ParticipantAgent("any", emptyMap(), emptyMap())));

        assertThat(evaluated).isSucceeded();
    }

    @ParameterizedTest
    @ArgumentsSource(ReferringConnectorContexts.class)
    void referringConnector_shouldEvaluatePolicy(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(EDC_NAMESPACE + "REFERRING_CONNECTOR"))
                                .operator(Operator.EQ)
                                .rightExpression(new LiteralExpression("http://any"))
                                .build())
                        .build()
                )
                .build();
        var claims = Map.<String, Object>of("referringConnector", "http://another");

        var evaluated = policyEngine.evaluate(policy, contextProvider.apply(new ParticipantAgent("any", claims, emptyMap())));

        assertThat(evaluated).isFailed();
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentContexts.class)
    void legacyPolicyEvaluationTime_shouldEvaluatePolicy(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policyContext = contextProvider.apply(new ParticipantAgent("any", emptyMap(), emptyMap()));

        assertThat(policyEngine.evaluate(evaluationTimePolicy(EDC_NAMESPACE + "POLICY_EVALUATION_TIME", OffsetDateTime.now().minusDays(1).toString()), policyContext)).isFailed();
        assertThat(policyEngine.evaluate(evaluationTimePolicy(EDC_NAMESPACE + "POLICY_EVALUATION_TIME", OffsetDateTime.now().plusDays(1).toString()), policyContext)).isSucceeded();
    }

    @Test
    void evaluationTime_shouldValidatePolicy() {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        assertThat(policyEngine.validate(evaluationTimePolicy(MDS_EVALUATION_TIME, "2027-01-01T00:00:00Z"))).isSucceeded();
        assertThat(policyEngine.validate(evaluationTimePolicy(MDS_EVALUATION_TIME, "not-an-instant"))).isFailed();
    }

    /**
     * Each MDS constraint function is bound to every scope where a participant agent is evaluated. How each operator
     * of the constraints evaluates on a contract request, against MDS and vanilla EDC, is covered by {@link PolicyConstraintsTest}.
     */
    @ParameterizedTest(name = "{0} in {1}")
    @MethodSource("mdsConstraintsInScopes")
    void mdsConstraint_shouldBeEvaluatedInScope(String constraint, String scope, Function<ParticipantAgent, PolicyContext> contextProvider,
                                                Policy policy, ParticipantAgent agent, boolean satisfied) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        var evaluated = policyEngine.evaluate(policy, contextProvider.apply(agent));

        assertThat(evaluated.succeeded()).isEqualTo(satisfied);
    }

    @Test
    void manualApproval_shouldNotBeSatisfiedInApprovalScope() {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = manualApprovalPolicy("true");
        var agent = new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap());

        assertThat(policyEngine.evaluate(policy, new ApprovalContractNegotiationPolicyContext(RUNTIME.getId(), agent, () -> null, () -> null))).isFailed();
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentContexts.class)
    void manualApproval_shouldBeIgnoredOutsideApprovalScope(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = manualApprovalPolicy("true");

        assertThat(policyEngine.evaluate(policy, contextProvider.apply(new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap())))).isSucceeded();
    }

    @Test
    void manualApproval_shouldValidatePolicy() {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        assertThat(policyEngine.validate(manualApprovalPolicy("true"))).isSucceeded();
        assertThat(policyEngine.validate(manualApprovalPolicy("false"))).isFailed();
    }

    private static Stream<Arguments> mdsConstraintsInScopes() {
        var tomorrow = Instant.now().plusSeconds(86400).toString();
        var yesterday = Instant.now().minusSeconds(86400).toString();
        var nonMember = new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap());
        var constraints = Stream.of(
                arguments("Membership satisfied", constraintPolicy(MDS_MEMBERSHIP, Operator.EQ, "active"), member("did:web:consumer"), true),
                arguments("Membership not satisfied", constraintPolicy(MDS_MEMBERSHIP, Operator.EQ, "active"), nonMember, false),
                arguments("ParticipantId satisfied", constraintPolicy(MDS_PARTICIPANT_ID, Operator.EQ, "did:web:consumer"), member("did:web:consumer"), true),
                arguments("ParticipantId not satisfied", constraintPolicy(MDS_PARTICIPANT_ID, Operator.EQ, "did:web:consumer"), member("did:web:another"), false),
                arguments("Group satisfied", constraintPolicy(MDS_GROUP, Operator.EQ, "parking-operators"), groupMember("public-transport,parking-operators"), true),
                arguments("Group not satisfied", constraintPolicy(MDS_GROUP, Operator.EQ, "parking-operators"), member("did:web:consumer"), false),
                arguments("EvaluationTime satisfied", evaluationTimePolicy(MDS_EVALUATION_TIME, tomorrow), nonMember, true),
                arguments("EvaluationTime not satisfied", evaluationTimePolicy(MDS_EVALUATION_TIME, yesterday), nonMember, false)
        ).toList();

        return constraints.stream().flatMap(constraint -> scopes().map(scope -> {
            var values = constraint.get();
            return arguments(values[0], scope.get()[0], scope.get()[1], values[1], values[2], values[3]);
        }));
    }

    private static Stream<Arguments> scopes() {
        Function<ParticipantAgent, PolicyContext> catalog = CatalogPolicyContext::new;
        Function<ParticipantAgent, PolicyContext> contractNegotiation = ContractNegotiationPolicyContext::new;
        Function<ParticipantAgent, PolicyContext> transferProcess = agent -> new TransferProcessPolicyContext(agent, null, Instant.now());
        return Stream.of(arguments("catalog", catalog), arguments("contract negotiation", contractNegotiation), arguments("transfer process", transferProcess));
    }

    private static Policy manualApprovalPolicy(String rightOperand) {
        return constraintPolicy(MDS_MANUAL_APPROVAL, Operator.EQ, rightOperand);
    }

    private static Policy evaluationTimePolicy(String leftOperand, String rightOperand) {
        return constraintPolicy(leftOperand, Operator.LT, rightOperand);
    }

    private static Policy constraintPolicy(String leftOperand, Operator operator, String rightOperand) {
        return Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(leftOperand))
                                .operator(operator)
                                .rightExpression(new LiteralExpression(rightOperand))
                                .build())
                        .build()
                )
                .build();
    }

    private static ParticipantAgent groupMember(String groups) {
        var groupMembershipCredential = VerifiableCredential.Builder.newInstance()
                .contexts(List.of("https://www.w3.org/ns/credentials/v2", "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"))
                .types(List.of("VerifiableCredential", "GroupMembershipCredential"))
                .issuer(new Issuer("did:web:issuer"))
                .issuanceDate(Instant.now())
                .credentialSubject(CredentialSubject.Builder.newInstance().id("did:web:consumer").claim("groups", groups).build())
                .build();
        return new ParticipantAgent("did:web:consumer", Map.of("vc", List.of(groupMembershipCredential)), emptyMap());
    }

    private static ParticipantAgent member(String did) {
        var membershipCredential = VerifiableCredential.Builder.newInstance()
                .contexts(List.of("https://www.w3.org/ns/credentials/v2", "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"))
                .types(List.of("VerifiableCredential", "MembershipCredential"))
                .issuer(new Issuer("did:web:issuer"))
                .issuanceDate(Instant.now())
                .credentialSubject(CredentialSubject.Builder.newInstance().id(did).claim("holderIdentifier", "consumer").build())
                .build();
        return new ParticipantAgent(did, Map.of("vc", List.of(membershipCredential)), emptyMap());
    }

    private static class ParticipantAgentContexts implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            return scopes().map(scope -> arguments(scope.get()[1]));
        }
    }

    private static class ReferringConnectorContexts implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            Function<ParticipantAgent, CatalogPolicyContext> catalog = CatalogPolicyContext::new;
            Function<ParticipantAgent, ContractNegotiationPolicyContext> contractNegotiation = ContractNegotiationPolicyContext::new;
            return Stream.of(arguments(catalog), arguments(contractNegotiation));
        }
    }
}
