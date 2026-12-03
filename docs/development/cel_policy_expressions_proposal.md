# CEL Policy Expressions Proposal

## Overview

This document evaluates replacing the MDS DCP policy functions, today implemented in Java, with
[CEL (Common Expression Language)](https://cel.dev) expressions evaluated by the EDC policy engine.

The goal is to move policy logic from code to data: a constraint's semantics become an expression that can be read,
reviewed and tested on its own, instead of a Java class that requires a release to change.

Related issue: [#702](https://github.com/Mobility-Data-Space/mds-edc/issues/702).

## Scope

Only the policy functions bound to the [MDS ODRL Profile](https://w3id.org/mobility-dataspace/2026/1/policy/) operands
that rely on DCP are in scope. The DAPS ones stay as they are, since DAPS is being phased out.

| Left operand                                                       | Current implementation             | In scope |
|--------------------------------------------------------------------|------------------------------------|----------|
| `https://w3id.org/mobility-dataspace/2026/1/policy/Membership`     | `MembershipPolicyFunction`         | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId`  | `ParticipantIdPolicyFunction`      | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/Group`          | `GroupPolicyFunction`              | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime` | `TimeIntervalPolicyFunction`       | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval` | `ManualApprovalPolicyFunction`     | no, it does not depend on the identity protocol and its `validate` step is part of the feature |
| `https://w3id.org/edc/v0.0.1/ns/REFERRING_CONNECTOR`               | `ReferringConnectorPolicyFunction` | no, DAPS |
| `https://w3id.org/edc/v0.0.1/ns/POLICY_EVALUATION_TIME`            | `TimeIntervalPolicyFunction`       | no, DAPS, deprecated |

## CEL Support in EDC

CEL support is part of the EDC Connector since `1.0.0-RC5`, so it is already available in the version used by MDS
(`1.0.0-RC8`). It is marked as experimental and is **not** included in the default BOMs
(`controlplane-base-bom`, `controlplane-dcp-bom`): modules have to be added explicitly
(see the upstream decision record `docs/developer/decision-records/2026-01-27-adopt-cel-expressions`).

| Module                     | Purpose                                                                                       |
|----------------------------|-----------------------------------------------------------------------------------------------|
| `cel-core`                 | `CelExpression` entity, in-memory store, CEL engine, policy engine binding                    |
| `decentralized-claims-cel` | Maps the DCP `vc` claim into CEL-friendly maps, adds VC helper functions                      |
| `cel-store-sql`            | PostgreSQL store for expressions                                                              |
| `cel-api-v5`               | `/v5/celexpressions` Management API (create, query, update, delete, test)                     |
| `partner-cel`              | Partner lookups (not needed here)                                                             |

### EDC version

This document is based on current Connector's main branch, that will be available for mds-edc in the next release (likely a RC9)

### Expression model

A `CelExpression` has:

- `leftOperand`: the constraint left operand it evaluates, e.g. `https://w3id.org/mobility-dataspace/2026/1/policy/Membership`
- `expression`: the CEL source, which must evaluate to a boolean
- `scopes`: the policy scopes it is bound to (all of them if empty)
- `supportedOperators`: the operators it accepts (all of them if empty)
- `description`

### Evaluation

`cel-core` registers a single dynamic function for `Permission`, `Duty` and `Prohibition` on the catalog, contract
negotiation, approval, transfer process and policy monitor contexts. For a constraint it:

1. selects the expressions registered for the constraint's left operand **and** supporting its operator
2. evaluates them and combines the results with a logical AND
3. evaluates the constraint to `false` if no expression matches, or if evaluation fails

Operator support is also checked when a policy definition is created: a constraint whose operator is not supported by
any expression is rejected.

Since expressions are selected by operator, a function that has different semantics per operator becomes one
expression per group of operators (e.g. `ParticipantId` positive and negative operators).

### Variables available to expressions

| Variable                     | Content                                                                       |
|------------------------------|-------------------------------------------------------------------------------|
| `this.leftOperand`           | the constraint left operand                                                   |
| `this.operator`              | the operator name, e.g. `EQ`, `IS_ANY_OF`                                     |
| `this.rightOperand`          | the right operand, a string or a list                                         |
| `now`                        | evaluation instant (CEL `timestamp`)                                          |
| `ctx.agent.id`               | counterparty identity                                                         |
| `ctx.agent.claims`           | counterparty claims; with `decentralized-claims-cel`, `vc` is a list of credential maps (`type`, `@context`, `credentialSubject`, `issuer`, and `issuanceDate`, `expirationDate` when present) |
| `ctx.agreement`              | the agreement (transfer process and policy monitor scopes)                    |
| `ctx.asset`, `ctx.contractDefinition` | the asset and contract definition (contract negotiation scopes)      |

### Functions available to expressions

On top of the standard CEL functions and macros (`exists`, `all`, `filter`, `map`, `in`, `timestamp()`, ...):

| Library                                    | Functions                                                                  |
|--------------------------------------------|----------------------------------------------------------------------------|
| `bindings` (after `1.0.0-RC8`)             | `cel.bind(name, value, expression)`: names a value inside an expression    |
| `strings` (after `1.0.0-RC8`)              | `split`, `join`, `replace`, `trim`, `lowerAscii`, `upperAscii`, `substring`, `indexOf`, `lastIndexOf`, `charAt`, `reverse`, `format`, `strings.quote` |
| `sets` (after `1.0.0-RC8`)                 | `sets.contains`, `sets.intersects`, `sets.equivalent`                      |
| `decentralized-claims-cel`                 | VC helpers, e.g. `withType`, `withContext`, `withIssuer`, `valid()`, `hasCredential`, `hasClaim`, `claim` |

CEL has no way to define new functions in an expression: additional functions can only be registered in Java
through the `CelFunctionRegistry`, and they can't reuse the names of the extension libraries.

## Mapping of the MDS Policy Functions

All the expressions below were evaluated with `dev.cel:cel:0.15.0`, configured as the EDC CEL engine on `main`
(standard macros, `strings`, `bindings` and `sets` libraries), against cases that mirror the unit tests of the
current Java functions. They don't use the `decentralized-claims-cel` helper functions, so they can be checked with
cel-java alone.

All of them are bound to the `catalog`, `contract.negotiation` and `transfer.process` scopes, as the Java functions are.

### Recognizing MDS credentials

`IS_MDS(c, T)` checks that the credential `c` is an MDS credential of type `T`: typed with the full IRI, or with the
short type and the MDS credentials context, exactly like `MdsCredentials` does:

```
c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/T'
    || (t == 'T' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))
```

Since CEL can't define functions, this fragment is written out in full in each expression
(see [Appendix A](#appendix-a-full-expressions)).

### Common structure

The `ParticipantId` and `Group` expressions share the same structure: they bind the right operand as a list (`ro`)
and the MDS credentials of the counterparty (`members`), then validate the right operand as the Java functions do
(one or more non-empty strings without `,`):

```
cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand],
cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, IS_MDS(c, T)) : [],
  ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(','))
  && BODY))
```

Only `T` and `BODY` change between them. The `'vc' in ctx.agent.claims` check makes the expression evaluate to
`false` when no credentials are presented, instead of failing with an evaluation error.

### Membership

Operators: `EQ`

```
this.rightOperand == 'active'
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, MembershipCredential))
```

### ParticipantId

`T` is `MembershipCredential`.

Operators `EQ`, `IS_ANY_OF`, `BODY`:

```
members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))
```

Operators `NEQ`, `IS_NONE_OF`, `BODY`:

```
members.exists(c, c.credentialSubject.exists(s, 'id' in s))
  && !members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))
```

### Group

`T` is `GroupMembershipCredential`. The `groups` claim is a comma-separated string, either under the `groups` key or
under its full IRI, so it is split and bound as `groups`:

```
cel.bind(groups, ('groups' in s ? s.groups.split(',') : [])
    + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'].split(',') : []),
  ...)
```

Operators `EQ`, `IS_ANY_OF`, `BODY`:

```
members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ..., sets.intersects(groups, ro))))
```

Operators `IS_ALL_OF`, `BODY`:

```
members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ..., sets.contains(groups, ro))))
```

Difference: the Java function merges the groups of all the subjects of a credential before checking `isAllOf`, the
expression checks each subject. MDS credentials have a single subject, so the result is the same.

### EvaluationTime

Operators: `EQ`, `NEQ`, `LT`, `LEQ`, `GT`, `GEQ`

```
cel.bind(t, timestamp(this.rightOperand),
  this.operator == 'EQ' ? now == t :
  this.operator == 'NEQ' ? now != t :
  this.operator == 'LT' ? now < t :
  this.operator == 'LEQ' ? now <= t :
  this.operator == 'GT' ? now > t :
  now >= t)
```

`timestamp()` parses RFC 3339 instants, offsets included, as the Java function does.

### Using the VC helper functions

The `decentralized-claims-cel` helpers could replace `IS_MDS`, e.g. for the membership credentials:

```
ctx.agent.claims.vc.withType('https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential')
  + ctx.agent.claims.vc.withType('MembershipCredential').withContext('https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')
```

They also offer `valid()`, which checks the credential validity period. That is redundant with the DCP verification,
which already rejects expired credentials. The expressions in this document stick to standard CEL so they can be
tested without an EDC runtime.

## Integration in MDS

### Modules

- add `cel-core`, `decentralized-claims-cel` and the new `mds-dcp-profile` extension (see below) to the DCP launchers
  (`connector-inmemory-dcp`, `connector-vault-postgresql-dcp`)
- remove the registrations of the in-scope left operands from the Java extensions: the policy engine always prefers a
  function registered in Java over the CEL one for the same left operand, so the two can't coexist. This means
  removing the `policy-membership` module and keeping only the legacy `POLICY_EVALUATION_TIME` key in
  `TimeIntervalPolicyExtension`

### Provisioning the expressions

The expressions of the MDS profile operands define what those operands mean in the dataspace: they must be the same
on every MDS connector. So they are not something a connector operator should register, through the API or through
configuration: they are shipped with the MDS connector, as the Java functions are today, and a connector started
from the MDS image (with `docker run`, docker-compose or a Helm chart) has them without any action.

#### Bundled expressions

The expressions are stored in a resource of a new extension (e.g. `mds-dcp-profile`), included in the DCP launchers:
`mds-cel-expressions.json`, a list of plain JSON objects with the `CelExpression` fields:

```json
[
  {
    "id": "mds-membership",
    "leftOperand": "https://w3id.org/mobility-dataspace/2026/1/policy/Membership",
    "scopes": ["catalog", "contract.negotiation", "transfer.process"],
    "supportedOperators": ["EQ"],
    "description": "MDS Membership: the counterparty presents an MDS MembershipCredential",
    "expression": "this.rightOperand == 'active' && 'vc' in ctx.agent.claims && ..."
  }
]
```

One entry per expression of [Appendix A](#appendix-a-full-expressions), so 6 entries. The unit tests of the extension
evaluate the expressions loaded from the same resource, against the cases of the current Java function tests: what
is tested is exactly what is shipped.

#### Seeding at startup

At every start the extension reconciles the bundled expressions with the store, through `CelPolicyExpressionService`:

- an expression that does not exist is created
- an expression that exists with a different content is updated, so a connector upgrade also upgrades the
  expressions, including the ones stored in a database
- an expression that exists with the same content is left untouched

`CelPolicyExpressionService.create` fails when the id already exists, so the extension looks the expression up first.
The service validates each expression (it must compile and return a boolean): an invalid expression fails the
startup, as an invalid configuration would.

Seeding runs in `prepare()`, as upstream does for the DCP scopes configured with `edc.iam.dcp.scopes.*`
(`DynamicDcpScopeConfigurationExtension`): it happens before any extension is started, so the Management API and the
protocol endpoints never serve requests while the MDS operands are unbound.

#### Ownership

- the ids of the bundled expressions use the `mds-` prefix, and they are owned by the connector: a change done
  through the API is overwritten at the next start. They change only with an MDS release, which is the right
  governance for constraints whose semantics are shared by the whole dataspace
- when a release removes an expression, the extension also deletes it, from a list of retired ids
- expressions are global, not scoped per participant context: that is not an issue, since an MDS connector runs a
  single participant context

#### Store

The in-memory store (the `cel-core` default) is enough: the expressions are recreated at every start, and every
replica seeds its own copy, so several replicas and rolling upgrades need no coordination.

If `cel-store-sql` is added later (e.g. to let operators manage expressions of their own left operands through the
API), the bundled expressions are reconciled in the shared database at every start, so the database follows the
connector version. A replica that starts with the same content as the other replicas changes nothing; a create
racing with another replica's create fails with a conflict, which the extension treats as success.

#### DCP scopes

The same extension registers the DCP scopes the MDS profile depends on, through `DcpScopeRegistry`, which already
creates or updates a scope by id. Today the operator has to configure the `MembershipCredential` default scope:

```env
EDC_IAM_DCP_SCOPES_MEMBERSHIP_ID=membership
EDC_IAM_DCP_SCOPES_MEMBERSHIP_TYPE=DEFAULT
EDC_IAM_DCP_SCOPES_MEMBERSHIP_VALUE=org.eclipse.dspace.dcp.vc.type:MembershipCredential:read
```

The extension registers it with the same id (`membership`), so these settings become unnecessary, and a connector
that still sets them registers the same scope twice, harmlessly. Which scope the `GroupMembershipCredential` needs
(a `DEFAULT` one, or a `POLICY` one bound to the `Group` operand) is decided as part of this work: no scope requests
it today.

#### Alternatives considered

- **Configuration** (`edc.policy.cel.expressions.<alias>.*` settings, or a file mounted from a Kubernetes ConfigMap):
  it fits expressions specific to a connector, not the MDS profile ones, which would have to be copied identically
  in every deployment. It could be proposed upstream, as the counterpart of the DCP scope configuration, if operators
  need their own expressions
- **External provisioning** (an init container, a Kubernetes Job or a Helm hook calling `/v5/celexpressions`): it
  requires exposing the Management API v5 (MDS currently exposes v4) with an admin credential, retries until the
  connector is ready, and the expressions are not versioned with the connector

### DAPS runtimes

All the policy extensions are currently included in `base-connector`, used by both the DAPS and DCP launchers. With
CEL only in the DCP launchers, a DAPS connector would no longer have any function bound to the MDS profile operands,
so creating a policy definition that uses them is rejected (`leftOperand ... is not bound to any scopes`) instead of
being accepted and always failing at evaluation, as today. This is arguably clearer, but it is a visible change for
DAPS users.

### Tests

`PoliciesTest` runs against `connector-inmemory` (mock IAM) and injects the credentials as claims. It needs a runtime
that includes the CEL modules: the `vc` claim mapping in `decentralized-claims-cel` works with injected
`VerifiableCredential` claims, so mock IAM is still fine. The existing test cases should pass unchanged: that is the
acceptance criteria for the replacement.

## Trade-offs

| | Java functions | CEL expressions |
|---|---|---|
| Changing semantics | code change and release | change of the bundled expressions and release |
| Readability | one class per operand, plus extension wiring | one expression per operand and operator group |
| Reuse | shared Java code (`MdsCredentials`) | `cel.bind` within an expression; across expressions fragments are copied |
| Right operand validation at policy creation | possible (`validate`, e.g. `EvaluationTime` rejects an invalid instant) | operator only: an invalid right operand fails at evaluation time |
| Failure reasons | detailed, e.g. `Counterparty groups [...] do not satisfy 'isAnyOf' [...]` | none when the expression evaluates to `false`, the evaluation error otherwise |
| Testing | unit tests | `/v5/celexpressions/test` endpoint, or unit tests evaluating the expressions |

The main cost is the loss of detailed failure reasons, which are useful when a negotiation fails. With the extension
libraries the expressions are reasonably compact; the remaining duplication is the MDS credential check, which is
repeated in every expression.

## Proposed Next Steps

1. once MDS is on the next EDC release, proof of concept on the DCP launchers: add the CEL modules and the
   `mds-dcp-profile` extension seeding the expressions of [Appendix A](#appendix-a-full-expressions) and the DCP
   scopes, remove the corresponding Java registrations, run `PoliciesTest` against it
2. define the DCP scope for the `GroupMembershipCredential`
3. decide whether the loss of failure reasons is acceptable, or whether it should be addressed upstream (e.g. letting
   an expression report a reason)

## Appendix A: Full Expressions

The expressions with all the fragments expanded, as they would be stored. They require an EDC release that includes the `strings`, `bindings` and `sets` extension libraries.

#### Membership (`EQ`)

```
this.rightOperand == 'active' && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))))
```

#### ParticipantId (`EQ`, `IS_ANY_OF`)

```
cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))))
```

#### ParticipantId (`NEQ`, `IS_NONE_OF`)

```
cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, 'id' in s)) && !members.exists(c, c.credentialSubject.exists(s, 'id' in s && s.id in ro))))
```

#### Group (`EQ`, `IS_ANY_OF`)

```
cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ('groups' in s ? s.groups.split(',') : []) + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'].split(',') : []), sets.intersects(groups, ro))))))
```

#### Group (`IS_ALL_OF`)

```
cel.bind(ro, type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand], cel.bind(members, 'vc' in ctx.agent.claims ? ctx.agent.claims.vc.filter(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))) : [], ro.size() > 0 && ro.all(x, type(x) == string && x != '' && !x.contains(',')) && members.exists(c, c.credentialSubject.exists(s, cel.bind(groups, ('groups' in s ? s.groups.split(',') : []) + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'].split(',') : []), sets.contains(groups, ro))))))
```

#### EvaluationTime (`EQ`, `NEQ`, `LT`, `LEQ`, `GT`, `GEQ`)

```
cel.bind(t, timestamp(this.rightOperand), this.operator == 'EQ' ? now == t : this.operator == 'NEQ' ? now != t : this.operator == 'LT' ? now < t : this.operator == 'LEQ' ? now <= t : this.operator == 'GT' ? now > t : now >= t)
```
