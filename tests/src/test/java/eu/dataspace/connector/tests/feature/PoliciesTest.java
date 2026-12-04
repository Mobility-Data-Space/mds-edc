package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.MdsParticipant;
import org.eclipse.edc.connector.controlplane.catalog.spi.policy.CatalogPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ApprovalContractNegotiationPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ContractNegotiationPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.TransferProcessPolicyContext;
import org.eclipse.edc.connector.controlplane.services.spi.policydefinition.PolicyDefinitionService;
import jakarta.json.Json;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.CredentialSubject;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.Issuer;
import org.eclipse.edc.iam.verifiablecredentials.spi.model.VerifiableCredential;
import org.eclipse.edc.junit.extensions.EmbeddedRuntime;
import org.eclipse.edc.junit.extensions.RuntimeExtension;
import org.eclipse.edc.junit.extensions.RuntimePerClassExtension;
import org.eclipse.edc.participant.spi.ParticipantAgent;
import org.eclipse.edc.participant.spi.ParticipantAgentPolicyContext;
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

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.restassured.http.ContentType.JSON;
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
    @ArgumentsSource(ParticipantAgentPolicyContexts.class)
    void legacyPolicyEvaluationTime_shouldEvaluatePolicy(ParticipantAgentPolicyContext policyContext) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        assertThat(policyEngine.evaluate(evaluationTimePolicy(EDC_NAMESPACE + "POLICY_EVALUATION_TIME", OffsetDateTime.now().minusDays(1).toString()), policyContext)).isFailed();
        assertThat(policyEngine.evaluate(evaluationTimePolicy(EDC_NAMESPACE + "POLICY_EVALUATION_TIME", OffsetDateTime.now().plusDays(1).toString()), policyContext)).isSucceeded();
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentPolicyContexts.class)
    void evaluationTime_shouldEvaluatePolicy(ParticipantAgentPolicyContext policyContext) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        assertThat(policyEngine.evaluate(evaluationTimePolicy(MDS_EVALUATION_TIME, Instant.now().minusSeconds(86400).toString()), policyContext)).isFailed();
        assertThat(policyEngine.evaluate(evaluationTimePolicy(MDS_EVALUATION_TIME, Instant.now().plusSeconds(86400).toString()), policyContext)).isSucceeded();
    }

    @Test
    void evaluationTime_shouldValidatePolicy() {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);

        assertThat(policyEngine.validate(evaluationTimePolicy(MDS_EVALUATION_TIME, "2027-01-01T00:00:00Z"))).isSucceeded();
        assertThat(policyEngine.validate(evaluationTimePolicy(MDS_EVALUATION_TIME, "not-an-instant"))).isFailed();
    }

    @Test
    void evaluationTime_shouldExpandLeftOperandWithMdsPolicyContext() {
        var policyDefinition = Json.createObjectBuilder()
                .add("@context", Json.createArrayBuilder()
                        .add("https://w3id.org/edc/connector/management/v2")
                        .add("https://w3id.org/mobility-dataspace/connector/management/v1")
                        .add("https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"))
                .add("@type", "PolicyDefinition")
                .add("@id", "mds-evaluation-time")
                .add("policy", Json.createObjectBuilder()
                        .add("@type", "Set")
                        .add("permission", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                .add("action", "use")
                                .add("constraint", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                        .add("leftOperand", "EvaluationTime")
                                        .add("operator", "lt")
                                        .add("rightOperand", "2999-01-01T00:00:00Z"))))))
                .build();

        RUNTIME.baseManagementRequest()
                .contentType(JSON)
                .body(policyDefinition.toString())
                .post("/policydefinitions")
                .then()
                .log().ifValidationFails()
                .statusCode(200);

        var stored = RUNTIME_EXTENSION.getService(PolicyDefinitionService.class).findById(RUNTIME.getId(), "mds-evaluation-time");
        assertThat(stored).isNotNull();
        var constraint = (AtomicConstraint) stored.getPolicy().getPermissions().get(0).getConstraints().get(0);
        assertThat(constraint.getLeftExpression()).isEqualTo(new LiteralExpression(MDS_EVALUATION_TIME));

        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var agent = new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap());
        assertThat(policyEngine.evaluate(stored.getPolicy(), new CatalogPolicyContext(agent))).isSucceeded();
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentContexts.class)
    void membership_shouldEvaluatePolicy(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = membershipPolicy();
        var membershipCredential = VerifiableCredential.Builder.newInstance()
                .contexts(List.of("https://www.w3.org/ns/credentials/v2", "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"))
                .types(List.of("VerifiableCredential", "MembershipCredential"))
                .issuer(new Issuer("did:web:issuer"))
                .issuanceDate(Instant.now())
                .credentialSubject(CredentialSubject.Builder.newInstance().id("did:web:consumer").claim("holderIdentifier", "consumer").build())
                .build();
        var member = new ParticipantAgent("did:web:consumer", Map.of("vc", List.of(membershipCredential)), emptyMap());
        var nonMember = new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap());

        assertThat(policyEngine.evaluate(policy, contextProvider.apply(member))).isSucceeded();
        assertThat(policyEngine.evaluate(policy, contextProvider.apply(nonMember))).isFailed();
    }

    @Test
    void membership_shouldExpandLeftOperandWithMdsPolicyContext() {
        var policyDefinition = Json.createObjectBuilder()
                .add("@context", Json.createArrayBuilder()
                        .add("https://w3id.org/edc/connector/management/v2")
                        .add("https://w3id.org/mobility-dataspace/connector/management/v1")
                        .add("https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"))
                .add("@type", "PolicyDefinition")
                .add("@id", "mds-members-only")
                .add("policy", Json.createObjectBuilder()
                        .add("@type", "Set")
                        .add("permission", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                .add("action", "use")
                                .add("constraint", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                        .add("leftOperand", "Membership")
                                        .add("operator", "eq")
                                        .add("rightOperand", "active"))))))
                .build();

        RUNTIME.baseManagementRequest()
                .contentType(JSON)
                .body(policyDefinition.toString())
                .post("/policydefinitions")
                .then()
                .log().ifValidationFails()
                .statusCode(200);

        var stored = RUNTIME_EXTENSION.getService(PolicyDefinitionService.class).findById(RUNTIME.getId(), "mds-members-only");
        assertThat(stored).isNotNull();
        var constraint = (AtomicConstraint) stored.getPolicy().getPermissions().get(0).getConstraints().get(0);
        assertThat(constraint.getLeftExpression()).isEqualTo(new LiteralExpression(MDS_MEMBERSHIP));
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentContexts.class)
    void participantId_shouldEvaluatePolicy(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(MDS_PARTICIPANT_ID))
                                .operator(Operator.EQ)
                                .rightExpression(new LiteralExpression("did:web:consumer"))
                                .build())
                        .build()
                )
                .build();

        assertThat(policyEngine.evaluate(policy, contextProvider.apply(member("did:web:consumer")))).isSucceeded();
        assertThat(policyEngine.evaluate(policy, contextProvider.apply(member("did:web:another")))).isFailed();
        assertThat(policyEngine.evaluate(policy, contextProvider.apply(new ParticipantAgent("did:web:consumer", emptyMap(), emptyMap())))).isFailed();
    }

    @Test
    void participantId_shouldEvaluatePolicyCreatedWithListRightOperand() {
        var policyDefinition = Json.createObjectBuilder()
                .add("@context", Json.createArrayBuilder()
                        .add("https://w3id.org/edc/connector/management/v2")
                        .add("https://w3id.org/mobility-dataspace/connector/management/v1")
                        .add("https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"))
                .add("@type", "PolicyDefinition")
                .add("@id", "mds-participant-ids")
                .add("policy", Json.createObjectBuilder()
                        .add("@type", "Set")
                        .add("permission", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                .add("action", "use")
                                .add("constraint", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                        .add("leftOperand", "ParticipantId")
                                        .add("operator", "isAnyOf")
                                        .add("rightOperand", Json.createArrayBuilder().add("did:web:consumer").add("did:web:operator")))))))
                .build();

        RUNTIME.baseManagementRequest()
                .contentType(JSON)
                .body(policyDefinition.toString())
                .post("/policydefinitions")
                .then()
                .log().ifValidationFails()
                .statusCode(200);

        var stored = RUNTIME_EXTENSION.getService(PolicyDefinitionService.class).findById(RUNTIME.getId(), "mds-participant-ids");
        assertThat(stored).isNotNull();
        var constraint = (AtomicConstraint) stored.getPolicy().getPermissions().get(0).getConstraints().get(0);
        assertThat(constraint.getLeftExpression()).isEqualTo(new LiteralExpression(MDS_PARTICIPANT_ID));

        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        assertThat(policyEngine.evaluate(stored.getPolicy(), new CatalogPolicyContext(member("did:web:operator")))).isSucceeded();
        assertThat(policyEngine.evaluate(stored.getPolicy(), new CatalogPolicyContext(member("did:web:another")))).isFailed();
    }

    @ParameterizedTest
    @ArgumentsSource(ParticipantAgentContexts.class)
    void group_shouldEvaluatePolicy(Function<ParticipantAgent, PolicyContext> contextProvider) {
        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(MDS_GROUP))
                                .operator(Operator.EQ)
                                .rightExpression(new LiteralExpression("parking-operators"))
                                .build())
                        .build()
                )
                .build();

        assertThat(policyEngine.evaluate(policy, contextProvider.apply(groupMember("public-transport,parking-operators")))).isSucceeded();
        assertThat(policyEngine.evaluate(policy, contextProvider.apply(groupMember("public-transport")))).isFailed();
        assertThat(policyEngine.evaluate(policy, contextProvider.apply(member("did:web:consumer")))).isFailed();
    }

    @Test
    void group_shouldEvaluatePolicyCreatedWithListRightOperand() {
        var policyDefinition = Json.createObjectBuilder()
                .add("@context", Json.createArrayBuilder()
                        .add("https://w3id.org/edc/connector/management/v2")
                        .add("https://w3id.org/mobility-dataspace/connector/management/v1")
                        .add("https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"))
                .add("@type", "PolicyDefinition")
                .add("@id", "mds-groups")
                .add("policy", Json.createObjectBuilder()
                        .add("@type", "Set")
                        .add("permission", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                .add("action", "use")
                                .add("constraint", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                        .add("leftOperand", "Group")
                                        .add("operator", "isAllOf")
                                        .add("rightOperand", Json.createArrayBuilder().add("parking-operators").add("transit-authorities")))))))
                .build();

        RUNTIME.baseManagementRequest()
                .contentType(JSON)
                .body(policyDefinition.toString())
                .post("/policydefinitions")
                .then()
                .log().ifValidationFails()
                .statusCode(200);

        var stored = RUNTIME_EXTENSION.getService(PolicyDefinitionService.class).findById(RUNTIME.getId(), "mds-groups");
        assertThat(stored).isNotNull();
        var constraint = (AtomicConstraint) stored.getPolicy().getPermissions().get(0).getConstraints().get(0);
        assertThat(constraint.getLeftExpression()).isEqualTo(new LiteralExpression(MDS_GROUP));

        var policyEngine = RUNTIME_EXTENSION.getService(PolicyEngine.class);
        assertThat(policyEngine.evaluate(stored.getPolicy(), new CatalogPolicyContext(groupMember("transit-authorities,parking-operators")))).isSucceeded();
        assertThat(policyEngine.evaluate(stored.getPolicy(), new CatalogPolicyContext(groupMember("parking-operators")))).isFailed();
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

    private Policy manualApprovalPolicy(String rightOperand) {
        return Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(MDS_MANUAL_APPROVAL))
                                .operator(Operator.EQ)
                                .rightExpression(new LiteralExpression(rightOperand))
                                .build())
                        .build()
                )
                .build();
    }

    private Policy evaluationTimePolicy(String leftOperand, String rightOperand) {
        return Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(leftOperand))
                                .operator(Operator.LT)
                                .rightExpression(new LiteralExpression(rightOperand))
                                .build())
                        .build()
                )
                .build();
    }

    private ParticipantAgent groupMember(String groups) {
        var groupMembershipCredential = VerifiableCredential.Builder.newInstance()
                .contexts(List.of("https://www.w3.org/ns/credentials/v2", "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"))
                .types(List.of("VerifiableCredential", "GroupMembershipCredential"))
                .issuer(new Issuer("did:web:issuer"))
                .issuanceDate(Instant.now())
                .credentialSubject(CredentialSubject.Builder.newInstance().id("did:web:consumer").claim("groups", groups).build())
                .build();
        return new ParticipantAgent("did:web:consumer", Map.of("vc", List.of(groupMembershipCredential)), emptyMap());
    }

    private ParticipantAgent member(String did) {
        var membershipCredential = VerifiableCredential.Builder.newInstance()
                .contexts(List.of("https://www.w3.org/ns/credentials/v2", "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"))
                .types(List.of("VerifiableCredential", "MembershipCredential"))
                .issuer(new Issuer("did:web:issuer"))
                .issuanceDate(Instant.now())
                .credentialSubject(CredentialSubject.Builder.newInstance().id(did).claim("holderIdentifier", "consumer").build())
                .build();
        return new ParticipantAgent(did, Map.of("vc", List.of(membershipCredential)), emptyMap());
    }

    private Policy membershipPolicy() {
        return Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_USE_ACTION_ATTRIBUTE).build())
                        .constraint(AtomicConstraint.Builder.newInstance()
                                .leftExpression(new LiteralExpression(MDS_MEMBERSHIP))
                                .operator(Operator.EQ)
                                .rightExpression(new LiteralExpression("active"))
                                .build())
                        .build()
                )
                .build();
    }

    private static class ParticipantAgentContexts implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            Function<ParticipantAgent, CatalogPolicyContext> catalog = CatalogPolicyContext::new;
            Function<ParticipantAgent, ContractNegotiationPolicyContext> contractNegotiation = ContractNegotiationPolicyContext::new;
            Function<ParticipantAgent, TransferProcessPolicyContext> transferProcess = agent -> new TransferProcessPolicyContext(agent, null, Instant.now());
            return Stream.of(arguments(catalog), arguments(contractNegotiation), arguments(transferProcess));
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

    private static class ParticipantAgentPolicyContexts implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            var participantAgent = new ParticipantAgent("any", emptyMap(), emptyMap());
            return Stream.of(
                    arguments(new CatalogPolicyContext(participantAgent)),
                    arguments(new ContractNegotiationPolicyContext(participantAgent)),
                    arguments(new TransferProcessPolicyContext(participantAgent, null, Instant.now()))
            );
        }
    }
}
