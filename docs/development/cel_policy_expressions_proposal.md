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

| Left operand                                               | Current implementation                  | In scope |
|------------------------------------------------------------|-----------------------------------------|----------|
| `https://w3id.org/mobility-dataspace/2026/1/policy/Membership`     | `MembershipPolicyFunction`              | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/ParticipantId`  | `ParticipantIdPolicyFunction`           | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/Group`          | `GroupPolicyFunction`                   | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/EvaluationTime` | `TimeIntervalPolicyFunction`            | yes      |
| `https://w3id.org/mobility-dataspace/2026/1/policy/ManualApproval` | `ManualApprovalPolicyFunction`          | no, it does not depend on the identity protocol and its `validate` step is part of the feature |
| `https://w3id.org/edc/v0.0.1/ns/REFERRING_CONNECTOR`               | `ReferringConnectorPolicyFunction`      | no, DAPS |
| `https://w3id.org/edc/v0.0.1/ns/POLICY_EVALUATION_TIME`            | `TimeIntervalPolicyFunction`            | no, DAPS, deprecated |

## CEL Support in EDC

CEL support is part of the EDC Connector since `1.0.0-RC5`, so it is available in the version used by MDS
(`1.0.0-RC8`). It is marked as experimental and is **not** included in the default BOMs
(`controlplane-base-bom`, `controlplane-dcp-bom`): modules have to be added explicitly
(see the upstream decision record `docs/developer/decision-records/2026-01-27-adopt-cel-expressions`).

| Module                     | Purpose                                                                                       |
|----------------------------|-----------------------------------------------------------------------------------------------|
| `cel-core`                 | `CelExpression` entity, in-memory store, CEL engine (`dev.cel:cel:0.11.1`), policy engine binding |
| `decentralized-claims-cel` | Maps the DCP `vc` claim into CEL-friendly maps, adds VC helper functions                      |
| `cel-store-sql`            | PostgreSQL store for expressions                                                              |
| `cel-api-v5`               | `/v5/celexpressions` Management API (create, query, update, delete, test)                     |
| `partner-cel`              | Partner lookups (not needed here)                                                             |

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
| `ctx.agent.claims`           | counterparty claims; with `decentralized-claims-cel`, `vc` is a list of credential maps (`type`, `@context`, `credentialSubject`, `issuer`, `issuanceDate`, `expirationDate`) |
| `ctx.agreement`              | the agreement (transfer process and policy monitor scopes)                    |
| `ctx.asset`, `ctx.contractDefinition` | the asset and contract definition (contract negotiation scopes)      |

## Mapping of the MDS Policy Functions

All the expressions below were evaluated with `dev.cel:cel:0.11.1`, configured as in EDC (standard macros, no
extensions), against cases that mirror the unit tests of the current Java functions. They only use the standard CEL
macros, so they don't depend on the `decentralized-claims-cel` helper functions.

All of them are bound to the `catalog`, `contract.negotiation` and `transfer.process` scopes, as the Java functions are.

For readability, the following fragments are shown by name. CEL has no way to define functions or variables, so they
have to be written out in full in each expression (see [Appendix](#appendix-full-expressions)):

- `IS_MDS(c, T)`: the credential `c` is an MDS credential of type `T`, so typed with the full IRI, or with the short
  type and the MDS credentials context, exactly like `MdsCredentials`:
  ```
  c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/T'
      || (t == 'T' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld')))
  ```
- `RO`: the right operand as a list:
  ```
  (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand])
  ```
- `VALID_RO`: the right operand is one or more non-empty strings without `,`, the validation done by the Java functions:
  ```
  RO.size() > 0 && RO.all(x, type(x) == string && x != '' && !x.contains(','))
  ```

The `'vc' in ctx.agent.claims` guard makes the expression evaluate to `false` when no credentials are presented,
instead of failing with an evaluation error.

### Membership

Operators: `EQ`

```
this.rightOperand == 'active'
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, MembershipCredential))
```

### ParticipantId

Operators: `EQ`, `IS_ANY_OF`

```
VALID_RO
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, MembershipCredential)
       && c.credentialSubject.exists(s, 'id' in s && s.id in RO))
```

Operators: `NEQ`, `IS_NONE_OF`

```
VALID_RO
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, MembershipCredential) && c.credentialSubject.exists(s, 'id' in s))
  && !ctx.agent.claims.vc.exists(c, IS_MDS(c, MembershipCredential)
       && c.credentialSubject.exists(s, 'id' in s && s.id in RO))
```

### Group

The `groups` claim is a comma-separated string, either under the `groups` key or under its full IRI. CEL standard
library has no `split()`, so values are matched with the delimiters around them, to avoid substring matches
(`flee` must not match `fleet`). `GROUPS(s)` is the concatenation of the two keys:

```
(('groups' in s ? s.groups : '') + ',' + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'] : ''))
```

Operators: `EQ`, `IS_ANY_OF`

```
VALID_RO
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, GroupMembershipCredential)
       && c.credentialSubject.exists(s, RO.exists(x, (',' + GROUPS(s) + ',').contains(',' + x + ','))))
```

Operators: `IS_ALL_OF`

```
VALID_RO
  && 'vc' in ctx.agent.claims
  && ctx.agent.claims.vc.exists(c, IS_MDS(c, GroupMembershipCredential)
       && c.credentialSubject.exists(s, RO.all(x, (',' + GROUPS(s) + ',').contains(',' + x + ','))))
```

Difference: the Java function merges the groups of all the subjects of a credential before checking `isAllOf`, the
expression checks each subject. MDS credentials have a single subject, so the result is the same.

### EvaluationTime

Operators: `EQ`, `NEQ`, `LT`, `LEQ`, `GT`, `GEQ`

```
this.operator == 'EQ' ? now == timestamp(this.rightOperand) :
this.operator == 'NEQ' ? now != timestamp(this.rightOperand) :
this.operator == 'LT' ? now < timestamp(this.rightOperand) :
this.operator == 'LEQ' ? now <= timestamp(this.rightOperand) :
this.operator == 'GT' ? now > timestamp(this.rightOperand) :
now >= timestamp(this.rightOperand)
```

`timestamp()` parses RFC 3339 instants, offsets included, as the Java function does.

## Integration in MDS

### Modules

- add `cel-core` and `decentralized-claims-cel` to the DCP launchers (`connector-inmemory-dcp`,
  `connector-vault-postgresql-dcp`), plus `cel-store-sql` if expressions are meant to be managed at runtime (see below)
- remove the registrations of the in-scope left operands from the Java extensions: the policy engine always prefers a
  function registered in Java over the CEL one for the same left operand, so the two can't coexist. This means
  removing the `policy-membership` module and keeping only the legacy `POLICY_EVALUATION_TIME` key in
  `TimeIntervalPolicyExtension`

### Provisioning the expressions

Two options:

1. **Seeded by MDS (recommended as a first step)**: an extension creates the expressions at startup, with fixed ids,
   when they are not present (as `AlwaysTruePolicyExtension` does for the `always-true` policy). The expressions are
   versioned with the connector, reviewed like code, and can't drift between deployments. The in-memory store is
   enough, since they are recreated at every start.
2. **Managed at runtime**: expressions are created and updated through the `/v5/celexpressions` API and stored with
   `cel-store-sql`. This is where CEL brings most of its value (policy changes without a release), but it requires
   exposing the Management API v5 (MDS currently exposes v4), the `management-api:admin` scope, and a process for
   who is allowed to change the semantics of MDS profile constraints.

Expressions are global, not scoped per participant context. This is not an issue for MDS, which runs a single
participant context.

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
| Changing semantics | code change and release | data change (seeded: still a release) |
| Readability | one class per operand, plus extension wiring | one expression per operand and operator group |
| Reuse | shared Java code (`MdsCredentials`) | none: fragments are copied in each expression |
| Right operand validation at policy creation | possible (`validate`, e.g. `EvaluationTime` rejects an invalid instant) | operator only: an invalid right operand fails at evaluation time |
| Failure reasons | detailed, e.g. `Counterparty groups [...] do not satisfy 'isAnyOf' [...]` | none when the expression evaluates to `false`, the evaluation error otherwise |
| Testing | unit tests | `/v5/celexpressions/test` endpoint, or unit tests evaluating the expressions |

The main costs are the loss of detailed failure reasons, which are useful when a negotiation fails, and the
verbosity caused by the lack of variables and string functions in the CEL environment.

The verbosity could be reduced by enabling some of the extension libraries shipped with cel-java
(`bindings` for `cel.bind`, `strings` for `split()`, `sets`) in the EDC CEL engine. That would require a change
upstream.

## Proposed Next Steps

1. proof of concept on the DCP launchers: add the CEL modules, seed the expressions above, remove the corresponding
   Java registrations, run `PoliciesTest` against it
2. decide between seeded and runtime-managed expressions
3. decide whether the loss of failure reasons is acceptable, or whether it should be addressed upstream (e.g. letting
   an expression report a reason)

## Appendix: Full Expressions

The expressions with all the fragments expanded, as they would be stored.

### Membership (`EQ`)

```
this.rightOperand == 'active' && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))))
```

### ParticipantId (`EQ`, `IS_ANY_OF`)

```
(type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).size() > 0 && (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).all(x, type(x) == string && x != '' && !x.contains(',')) && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))) && c.credentialSubject.exists(s, 'id' in s && s.id in (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand])))
```

### ParticipantId (`NEQ`, `IS_NONE_OF`)

```
(type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).size() > 0 && (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).all(x, type(x) == string && x != '' && !x.contains(',')) && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))) && c.credentialSubject.exists(s, 'id' in s)) && !ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/MembershipCredential' || (t == 'MembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))) && c.credentialSubject.exists(s, 'id' in s && s.id in (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand])))
```

### Group (`EQ`, `IS_ANY_OF`)

```
(type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).size() > 0 && (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).all(x, type(x) == string && x != '' && !x.contains(',')) && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))) && c.credentialSubject.exists(s, (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).exists(x, (',' + (('groups' in s ? s.groups : '') + ',' + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'] : '')) + ',').contains(',' + x + ','))))
```

### Group (`IS_ALL_OF`)

```
(type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).size() > 0 && (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).all(x, type(x) == string && x != '' && !x.contains(',')) && 'vc' in ctx.agent.claims && ctx.agent.claims.vc.exists(c, c.type.exists(t, t == 'https://w3id.org/mobility-dataspace/2026/1/credentials/GroupMembershipCredential' || (t == 'GroupMembershipCredential' && c['@context'].exists(x, x == 'https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld'))) && c.credentialSubject.exists(s, (type(this.rightOperand) == list ? this.rightOperand : [this.rightOperand]).all(x, (',' + (('groups' in s ? s.groups : '') + ',' + ('https://w3id.org/mobility-dataspace/2026/1/credentials/groups' in s ? s['https://w3id.org/mobility-dataspace/2026/1/credentials/groups'] : '')) + ',').contains(',' + x + ','))))
```

### EvaluationTime (`EQ`, `NEQ`, `LT`, `LEQ`, `GT`, `GEQ`)

```
this.operator == 'EQ' ? now == timestamp(this.rightOperand) : this.operator == 'NEQ' ? now != timestamp(this.rightOperand) : this.operator == 'LT' ? now < timestamp(this.rightOperand) : this.operator == 'LEQ' ? now <= timestamp(this.rightOperand) : this.operator == 'GT' ? now > timestamp(this.rightOperand) : now >= timestamp(this.rightOperand)
```
