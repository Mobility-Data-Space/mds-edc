# MDS Policy Constraints as CEL Expressions

This document describes the [CEL (Common Expression Language)](https://cel.dev) expressions that an EDC control plane
needs, to evaluate the constraints of the [MDS ODRL Profile](https://w3id.org/mobility-dataspace/2026/1/policy/) as an
MDS connector does. The expressions are registered through the Management API.

It applies to EDC `1.0.0` control planes that are not the MDS EDC Connector, e.g. the upstream control plane image
configured as described in [MDS Profile for an EDC Connector](./edc_connector_mds_profile.md): the MDS EDC Connector evaluates
these constraints with its own policy extensions, so no expression needs to be registered there. When a policy
function is registered in Java for a left operand, it always takes precedence over the CEL expressions for the same
left operand, which are then never evaluated.

The expressions cover the constraints that rely on the credentials presented through DCP, the evaluation time and the
manual approval of contract negotiations:

| Constraint       | Left operand                                                       | Operators                                |
|------------------|--------------------------------------------------------------------|------------------------------------------|
| `Membership`     | `https://w3id.org/mobility-dataspace/2026/1/policy/Membership`     | `eq`                                     |
| `ParticipantId`  | `https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId`  | `eq`, `neq`, `isAnyOf`, `isNoneOf`       |
| `Group`          | `https://w3id.org/mobility-dataspace/2026/1/policy/Group`          | `eq`, `isAnyOf`, `isAllOf`               |
| `EvaluationTime` | `https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime` | `eq`, `neq`, `lt`, `lteq`, `gt`, `gteq`  |
| `ManualApproval` | `https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval` | `eq`                                     |

See [Policy Definition](../usage/management_api/policy_definition.md#mds-policy-constraints) for the meaning of each
constraint and how to use it in a policy.

## Prerequisites

The control plane must include these EDC modules, which are not part of the default control plane BOMs:

| Module                                   | Purpose                                                                     |
|------------------------------------------|-----------------------------------------------------------------------------|
| `org.eclipse.edc:cel-core`               | evaluates the constraints with the registered CEL expressions               |
| `org.eclipse.edc:decentralized-claims-cel` | exposes the credentials presented through DCP to the expressions          |
| `org.eclipse.edc:management-api-v5`      | Management API v5, which includes the CEL expression endpoints (`cel-api-v5`) |
| `org.eclipse.edc:cel-store-sql`          | stores the expressions in PostgreSQL                                        |

- **Persistence**: `cel-store-sql` is loaded only with `edc.feature.persistence=postgres`. Without it, the expressions
  are kept in memory and have to be registered again after every restart
- **Authorization**: the CEL expression endpoints require the `management-api:admin` scope
- **Credentials**: the counterparty has to present its MDS credentials. The `MembershipCredential` is requested with
  the DCP default scope described in the [Identity Wallet Deployment](./wallet_deployment.md) guide
  (`EDC_IAM_DCP_SCOPES_MEMBERSHIP_*`). The `Group` constraint also needs the counterparty's MDS
  `GroupMembershipCredential`

## Register the Expressions

Every expression is registered with:

```http
POST <MANAGEMENT_URL>/v5/celexpressions
Content-Type: application/json
```

The seven request bodies below register everything needed. Each expression is bound to the policy scopes where it is
evaluated: `catalog`, `contract.negotiation` and `transfer.process`, or `approval.contract.negotiation` for
`ManualApproval`. A constraint is ignored in the scopes none of its expressions is bound to. Each expression also
declares the operators it supports: a policy definition with
a constraint using an operator that no expression supports is rejected when it is created. When more than one
expression is registered for the same left operand, the ones supporting the constraint's operator are evaluated, and
all of them have to be satisfied.

Registering an expression with an id that already exists fails with `409 Conflict`: to change it, send the same body
with `PUT <MANAGEMENT_URL>/v5/celexpressions/{id}`.

### How the MDS credentials are recognized

The `Membership`, `ParticipantId` and `Group` expressions only consider the counterparty's MDS credentials: a
credential typed with the full IRI (e.g. `https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential`),
or with the short type (e.g. `MembershipCredential`) and the MDS credentials context
`https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld` in its `@context`. A `MembershipCredential` of
another dataspace doesn't satisfy them.

The `ParticipantId` and `Group` expressions also check the right operand: it must be one or more non-empty strings
without `,`, otherwise the constraint is not satisfied.

### Membership

Satisfied when the right operand is `active` and the counterparty presents an MDS `MembershipCredential`.

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-membership",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/Membership",
  "description": "MDS Membership: the counterparty presents an MDS MembershipCredential",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "EQ"
  ],
  "expression": "this.rightOperand == 'active' && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))))"
}
```

### ParticipantId

The counterparty's participant id is the `credentialSubject.id` of its MDS `MembershipCredential`. Two expressions: one
for `eq` and `isAnyOf`, satisfied when the participant id is one of the right operand:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-participant-id",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId",
  "description": "MDS ParticipantId: the counterparty DID, from its MDS MembershipCredential, is one of the right operand",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "EQ",
    "IS_ANY_OF"
  ],
  "expression": "cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))))"
}
```

and one for `neq` and `isNoneOf`, satisfied when the counterparty has a participant id and it is none of the right
operand:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-participant-id-exclusion",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId",
  "description": "MDS ParticipantId: the counterparty DID, from its MDS MembershipCredential, is none of the right operand",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "NEQ",
    "IS_NONE_OF"
  ],
  "expression": "cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, 'id' in s)) && !members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))))"
}
```

### Group

The counterparty's groups are the comma-separated `groups` claim of its MDS `GroupMembershipCredential`. Two
expressions: one for `eq` and `isAnyOf`, satisfied when the counterparty belongs to at least one of the right operand
groups:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-group",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/Group",
  "description": "MDS Group: the counterparty belongs to one of the right operand groups, from its MDS GroupMembershipCredential",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "EQ",
    "IS_ANY_OF"
  ],
  "expression": "cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ('groups' in s ? s.groups.split(',') : []) + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'].split(',') : []), sets.intersects(groups, ro))))))"
}
```

and one for `isAllOf`, satisfied when it belongs to all of them:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-group-all",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/Group",
  "description": "MDS Group: the counterparty belongs to all the right operand groups, from its MDS GroupMembershipCredential",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "IS_ALL_OF"
  ],
  "expression": "cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ('groups' in s ? s.groups.split(',') : []) + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'].split(',') : []), sets.contains(groups, ro))))))"
}
```

### EvaluationTime

Compares the instant of the evaluation with the right operand, an RFC 3339 instant (e.g. `2027-01-01T00:00:00Z`). A
right operand that is not a valid instant doesn't satisfy the constraint.

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-evaluation-time",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime",
  "description": "MDS EvaluationTime: the evaluation instant compared to the right operand, an RFC 3339 instant",
  "scopes": [
    "catalog",
    "contract.negotiation",
    "transfer.process"
  ],
  "supportedOperators": [
    "EQ",
    "NEQ",
    "LT",
    "LEQ",
    "GT",
    "GEQ"
  ],
  "expression": "cel.bind(t, timestamp(this.rightOperand), this.operator == 'EQ' ? now == t : this.operator == 'NEQ' ? now != t : this.operator == 'LT' ? now < t : this.operator == 'LEQ' ? now <= t : this.operator == 'GT' ? now > t : now >= t)"
}
```

### ManualApproval

Holds the provider's contract negotiations for manual approval. The expression is bound only to the
`approval.contract.negotiation` scope, which EDC evaluates on a provider negotiation in `REQUESTED` state: there it is
never satisfied, so the negotiation stays in `REQUESTED` until it is approved or rejected through the Management API,
see [Manual Contract Negotiation Approval](../usage/mds_features/contract_negotiation_manual_approval_rejection.md). In
the other scopes the constraint is ignored, so it doesn't prevent the consumer from seeing the offer in the catalog or
from requesting it.

The right operand is expected to be `true`, as in the MDS policy profile, but the expression doesn't check it: any
`ManualApproval` constraint with the `eq` operator holds the negotiation.

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpression",
  "@id": "mds-manual-approval",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval",
  "description": "MDS ManualApproval: never satisfied when the provider evaluates the negotiation for approval, so the negotiation is held until it is approved or rejected",
  "scopes": [
    "approval.contract.negotiation"
  ],
  "supportedOperators": [
    "EQ"
  ],
  "expression": "false"
}
```

The deprecated `manualApproval` private property of contract definitions is not covered: use a contract policy with
the `ManualApproval` constraint instead.

## Verify the Expressions

The registered expressions are returned by `GET <MANAGEMENT_URL>/v5/celexpressions/{id}`, or queried with
`POST <MANAGEMENT_URL>/v5/celexpressions/request` and a `QuerySpec`.

An expression can be evaluated without a policy with `POST <MANAGEMENT_URL>/v5/celexpressions/test`: `params` is the
context of the evaluation, where `agent.claims.vc` holds the credentials presented by the counterparty. For example,
for the `Membership` expression:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2"
  ],
  "@type": "CelExpressionTestRequest",
  "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/Membership",
  "operator": "EQ",
  "rightOperand": "active",
  "expression": "this.rightOperand == 'active' && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))))",
  "params": {
    "agent": {
      "id": "did:web:alice.example.com",
      "claims": {
        "vc": [
          {
            "@context": [
              "https://www.w3.org/2018/credentials/v1",
              "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld"
            ],
            "type": [
              "VerifiableCredential",
              "MembershipCredential"
            ],
            "credentialSubject": [
              {
                "id": "did:web:alice.example.com"
              }
            ]
          }
        ]
      }
    }
  }
}
```

returns:

```json
{
  "@type": "CelExpressionTestResponse",
  "evaluationResult": true
}
```

With a credential whose `@context` doesn't include the MDS credentials context, `evaluationResult` is `false`.

The `rightOperand` of a test request is a single string: a list of values, as used with `isAnyOf`, `isNoneOf` and
`isAllOf`, can't be tested this way.

## Known Limitations

- **Failure reasons**: when a constraint is not satisfied, the evaluation doesn't report why, e.g. which groups the
  counterparty has. An expression that fails to evaluate is logged as an error by the control plane
- **Right operand validation**: only the operator of a constraint is checked when a policy definition is created. An
  invalid right operand, like a malformed `EvaluationTime` instant, is only detected when the policy is evaluated,
  and the constraint is not satisfied
- **Credentials without `id`**: when the counterparty presents a credential that has no `id` (it is optional in the
  Verifiable Credentials data model), the evaluation of every expression reading its credentials fails, and the
  constraint is not satisfied. Credentials issued by the MDS issuer always have an `id`
- **Several replicas**: each control plane keeps the expressions in memory for
  `edc.policy.cel.expressions.cache.ttl.ms` milliseconds (`5000` by default), so a change done through one replica
  is applied by the others within that time
