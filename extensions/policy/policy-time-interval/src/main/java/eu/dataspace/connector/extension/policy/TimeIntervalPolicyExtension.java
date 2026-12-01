package eu.dataspace.connector.extension.policy;

import org.eclipse.edc.connector.controlplane.catalog.spi.policy.CatalogPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ContractNegotiationPolicyContext;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.TransferProcessPolicyContext;
import org.eclipse.edc.participant.spi.ParticipantAgentPolicyContext;
import org.eclipse.edc.policy.engine.spi.PolicyEngine;
import org.eclipse.edc.policy.engine.spi.RuleBindingRegistry;
import org.eclipse.edc.policy.model.Duty;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Prohibition;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;

import java.time.Instant;

import static eu.dataspace.connector.extension.policy.TimeIntervalPolicyExtension.NAME;
import static org.eclipse.edc.jsonld.spi.PropertyAndTypeNames.ODRL_USE_ACTION_ATTRIBUTE;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;

/**
 * Registers the MDS {@code EvaluationTime} constraint function on catalog, contract negotiation and transfer process scopes.
 * <p>
 * Example:
 * <pre>
 * { "leftOperand": "EvaluationTime", "operator": "lt", "rightOperand": "2027-01-01T00:00:00Z" }
 * </pre>
 * with the {@code https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld} context.
 * <p>
 * The legacy {@code POLICY_EVALUATION_TIME} left operand (EDC namespace), still used by DAPS connectors, is registered as
 * well, on permissions only, and evaluated the same way, but it is deprecated.
 */
@Extension(NAME)
public class TimeIntervalPolicyExtension implements ServiceExtension {

    static final String NAME = "Time Interval Policy";
    static final String EVALUATION_TIME_CONSTRAINT_KEY = "https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime";

    /**
     * @deprecated use {@link #EVALUATION_TIME_CONSTRAINT_KEY} instead.
     */
    @Deprecated(since = "3.0.0")
    static final String POLICY_EVALUATION_TIME_CONSTRAINT_KEY = EDC_NAMESPACE + "POLICY_EVALUATION_TIME";

    @Inject
    private RuleBindingRegistry ruleBindingRegistry;

    @Inject
    private PolicyEngine policyEngine;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void initialize(ServiceExtensionContext context) {
        registerFunctionAndBindTo(CatalogPolicyContext.class, CatalogPolicyContext.CATALOG_SCOPE);
        registerFunctionAndBindTo(ContractNegotiationPolicyContext.class, ContractNegotiationPolicyContext.NEGOTIATION_SCOPE);
        registerFunctionAndBindTo(TransferProcessPolicyContext.class, TransferProcessPolicyContext.TRANSFER_SCOPE);
    }

    private <C extends ParticipantAgentPolicyContext> void registerFunctionAndBindTo(Class<C> contextClass, String scope) {
        ruleBindingRegistry.bind(ODRL_USE_ACTION_ATTRIBUTE, scope);

        ruleBindingRegistry.bind(EVALUATION_TIME_CONSTRAINT_KEY, scope);
        policyEngine.registerFunction(contextClass, Permission.class, EVALUATION_TIME_CONSTRAINT_KEY, new TimeIntervalPolicyFunction<>(Instant::now));
        policyEngine.registerFunction(contextClass, Duty.class, EVALUATION_TIME_CONSTRAINT_KEY, new TimeIntervalPolicyFunction<>(Instant::now));
        policyEngine.registerFunction(contextClass, Prohibition.class, EVALUATION_TIME_CONSTRAINT_KEY, new TimeIntervalPolicyFunction<>(Instant::now));

        ruleBindingRegistry.bind(POLICY_EVALUATION_TIME_CONSTRAINT_KEY, scope);
        policyEngine.registerFunction(contextClass, Permission.class, POLICY_EVALUATION_TIME_CONSTRAINT_KEY, new TimeIntervalPolicyFunction<>(Instant::now));
    }

}
