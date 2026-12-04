package eu.dataspace.connector.extension.negotiation.manual.approval;

import eu.dataspace.connector.extension.negotiation.manual.approval.logic.ManualApprovalPolicyFunction;
import eu.dataspace.connector.extension.negotiation.manual.approval.logic.ManualApprovalValidator;
import org.eclipse.edc.connector.controlplane.contract.spi.policy.ApprovalContractNegotiationPolicyContext;
import org.eclipse.edc.policy.engine.spi.PolicyEngine;
import org.eclipse.edc.policy.engine.spi.RuleBindingRegistry;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.ServiceExtensionContext;

import static eu.dataspace.connector.extension.negotiation.manual.approval.ManualNegotiationApprovalExtension.NAME;
import static eu.dataspace.connector.extension.negotiation.manual.approval.logic.ManualApprovalPolicyFunction.MANUAL_APPROVAL_CONSTRAINT_KEY;
import static org.eclipse.edc.connector.controlplane.contract.spi.policy.ApprovalContractNegotiationPolicyContext.APPROVAL_SCOPE;

/**
 * Holds provider negotiations for manual approval, through the EDC {@code approval.contract.negotiation} policy scope,
 * when:
 * <ul>
 *     <li>the contract policy has a permission with the MDS {@code ManualApproval} constraint, e.g.
 *     {@code { "leftOperand": "ManualApproval", "operator": "eq", "rightOperand": "true" }}</li>
 *     <li>(deprecated) the contract definition has the {@code manualApproval} private property set to {@code true}</li>
 * </ul>
 * Approval and rejection are handled by the EDC contract negotiation API.
 */
@Extension(NAME)
public class ManualNegotiationApprovalExtension implements ServiceExtension {

    static final String NAME = "Manual Negotiation Approval";

    @Inject
    private PolicyEngine policyEngine;
    @Inject
    private RuleBindingRegistry ruleBindingRegistry;
    @Inject
    private Monitor monitor;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void initialize(ServiceExtensionContext context) {
        ruleBindingRegistry.bind(MANUAL_APPROVAL_CONSTRAINT_KEY, APPROVAL_SCOPE);
        policyEngine.registerFunction(ApprovalContractNegotiationPolicyContext.class, Permission.class,
                MANUAL_APPROVAL_CONSTRAINT_KEY, new ManualApprovalPolicyFunction());

        policyEngine.registerPreValidator(ApprovalContractNegotiationPolicyContext.class, new ManualApprovalValidator(monitor));
    }

}
