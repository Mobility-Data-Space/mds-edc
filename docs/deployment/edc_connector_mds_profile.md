# MDS Profile for an EDC Connector

This document describes how to configure an upstream [Eclipse EDC](https://github.com/eclipse-edc/Connector) control
plane, with no MDS extension, so that it joins an MDS dataspace with the features of the MDS EDC Connector. Everything
is done with the settings of the runtime and with its Management API: the "MDS profile" is a set of settings,
JSON-LD contexts, CEL expressions and a JSON schema, plus the MDS data plane for the data transfers.

It applies to the upstream control plane image `ghcr.io/eclipse-edc/controlplane:1.0.0`, with the DCP identity
(DAPS is not supported). Every step is exercised by the end-to-end tests of this repository, which run the image
against the MDS EDC Connector, as consumer and as provider (see [Verification](#verification)).

## Overview

| MDS feature                                   | On the EDC control plane                                                                                         |
|-----------------------------------------------|------------------------------------------------------------------------------------------------------------------|
| Identity, MDS membership                      | DCP with the MDS wallet and the credentials of the MDS issuer: [Identity](#identity-dcp)                          |
| Dataspace Protocol                            | the DSP 2025-1 profile of the participant context: [Participant Context](#participant-context)                    |
| Catalog, contract negotiation                 | native, through the Management API v5                                                                            |
| Data transfers (HTTP, S3, Azure Blob, Kafka)  | the [MDS data plane](./data_plane_deployment.md), registered on the participant context: [Data Plane](#data-plane) |
| MDS policy constraints                        | CEL expressions: [Policy Constraints](#policy-constraints)                                                       |
| Manual contract negotiation approval          | a CEL expression in the approval scope, native approve/reject endpoints: [Policy Constraints](#policy-constraints) |
| Contract agreement retirement                 | native, through the Management API v5 (`/contractagreements/{id}/retire`, `/unretire`)                           |
| Semantic validation of the asset properties   | a JSON schema registered through the Management API: [Asset Semantic Validation](#asset-semantic-validation)     |
| MDS vocabulary in the Management API requests | the MDS JSON-LD contexts, cached by the control plane: [MDS JSON-LD Contexts](#mds-json-ld-contexts)               |
| Observer                                      | the observer of the MDS data plane, fed by the participant context callbacks: [Observer](#observer)              |

Not covered: the Logging House, the deprecated MDS Management API endpoints and properties (e.g. the `manualApproval`
private property of contract definitions), and the data flow management API ([#759](https://github.com/Mobility-Data-Space/mds-edc/issues/759)).

The EDC control plane is a multi-participant runtime: the dataspace participant is a *participant context* of the
runtime, created and configured through the Management API, and every Management API resource is scoped to it
(`<management-api>/v5/participants/<participant context id>/...`).

## Prerequisites

- **PostgreSQL** and **HashiCorp Vault** for the control plane
- **The MDS Identity Wallet** with a participant context for the connector, and its MDS credentials
  (`MembershipCredential`, and `GroupMembershipCredential` to be evaluated against `Group` constraints) issued by the
  MDS issuer: see [Identity Wallet Deployment](./wallet_deployment.md)
- **An OAuth2 authorization server** that issues the Management API tokens, e.g. [jwtlet](https://github.com/eclipse-cfm/jwtlet)
- **The MDS data plane**, for the data transfers and the observer: see [Data Plane Deployment](./data_plane_deployment.md)

## Runtime Configuration

The settings of the runtime, shared by all its participant contexts. As for any EDC runtime, they can also be passed as
environment variables (`edc.dsp.callback.virtual` → `EDC_DSP_CALLBACK_VIRTUAL`).

```properties
# API endpoints
web.http.port=8181
web.http.path=/api
web.http.management.port=8182
web.http.management.path=/api/management
web.http.protocol.port=8282
web.http.protocol.path=/api/dsp
web.http.signaling.port=8186
web.http.signaling.path=/api/signaling
web.http.version.port=8183
web.http.version.path=/api/version

# The DSP callback address advertised to the counterparties: the public URL of the protocol API. In virtual mode the
# participant context is appended to it, as <address>/<participant context id>/http-dsp-profile-2025-1
edc.dsp.callback.address=https://my-connector.example.com/api/dsp
edc.dsp.callback.virtual=true

# Management API v5: authorized with the JWTs of the authorization server
edc.iam.oauth2.issuer=https://my-authorization-server
edc.iam.oauth2.jwks.url=https://my-authorization-server/.well-known/jwks.json

# DCP: the MDS issuer and the MDS credential types it is trusted for
edc.iam.trustedissuer.mds.id=did:web:<mds issuer host>
edc.iam.trustedissuer.mds.supportedtypes=["MembershipCredential", "GroupMembershipCredential"]
# the MembershipCredential is requested on every request
edc.iam.dcp.scopes.membership.id=membership
edc.iam.dcp.scopes.membership.type=DEFAULT
edc.iam.dcp.scopes.membership.value=org.eclipse.dspace.dcp.vc.type:MembershipCredential:read
# the GroupMembershipCredential is requested only for the policies with an MDS Group constraint
edc.iam.dcp.scopes.group.id=group
edc.iam.dcp.scopes.group.type=POLICY
edc.iam.dcp.scopes.group.prefix.mapping=https://w3id.org/mobility-dataspace/2026/1/policy/Group
edc.iam.dcp.scopes.group.value=org.eclipse.dspace.dcp.vc.type:GroupMembershipCredential:read

# The MDS JSON-LD contexts, cached from local files (see MDS JSON-LD Contexts)
edc.jsonld.document.mds-management.url=https://w3id.org/mobility-dataspace/connector/management/v1
edc.jsonld.document.mds-management.path=/app/contexts/mds-management-context-v1.jsonld
edc.jsonld.document.mds-policy.url=https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld
edc.jsonld.document.mds-policy.path=/app/contexts/mds-policy-context-2026-1.jsonld

# Vault
edc.feature.vault=hashicorp
edc.vault.hashicorp.url=https://my-vault:8200
edc.vault.hashicorp.token=<vault token>

# Persistence: without it everything is kept in memory, including the participant contexts, the CEL expressions and
# the schemas registered through the Management API
edc.feature.persistence=postgres
edc.datasource.default.url=jdbc:postgresql://my-postgres:5432/connector
edc.datasource.default.user=<user>
edc.datasource.default.password=<password>
```

### Identity (DCP)

- **Trusted issuer**: the credentials of the MDS issuer are accepted only for the types listed in
  `supportedtypes`. A `GroupMembershipCredential` missing from the list is ignored, and every `Group` constraint fails
- **Scopes**: the `MembershipCredential` is requested from the counterparty on every DSP request (`DEFAULT` scope),
  the `GroupMembershipCredential` only when the policy being evaluated has a constraint whose left operand starts with
  the `prefix.mapping` (`POLICY` scope). Without the `group` scope, a counterparty never presents its groups
- **`did:web`**: DIDs are resolved over HTTPS (`edc.iam.did.web.use.https`, `true` by default)

The settings of the participant identity (DID, STS client) are set on the participant context, see
[Participant Context](#participant-context).

### MDS JSON-LD Contexts

The terms the MDS documentation uses in the Management API requests come from two JSON-LD contexts, which the MDS
connector caches and which the control plane has to cache as well, since it doesn't fetch remote contexts:

| Context                                                             | File                                                                                                                                | Defines                                                                                       |
|---------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| `https://w3id.org/mobility-dataspace/connector/management/v1`       | [`mds-management-context-v1.jsonld`](../../extensions/management-jsonld-context/src/main/resources/document/mds-management-context-v1.jsonld) | the prefixes of the asset properties (`mobilitydcatap:`, `mobilitydcatap-theme:`, `owl:`, `adms:`, ...) |
| `https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld` | [`mds-policy-context-2026-1.jsonld`](../../extensions/management-jsonld-context/src/main/resources/document/mds-policy-context-2026-1.jsonld) | the compact terms of the MDS policy constraints (`Membership`, `ParticipantId`, ...)            |

Mount the files in the container and set `edc.jsonld.document.<alias>.url` and `.path` for each of them, as in the
[Runtime Configuration](#runtime-configuration). A request then lists them after the EDC management context, e.g.:

```json
"@context": [
  "https://w3id.org/edc/connector/management/v2",
  "https://w3id.org/mobility-dataspace/connector/management/v1",
  "https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"
]
```

Without them, the MDS terms can still be written as full IRIs.

## Management API Authentication

The Management API v5 accepts only JWTs signed by the authorization server of `edc.iam.oauth2.*`:

| Operations                                                                                   | Token                                                        |
|----------------------------------------------------------------------------------------------|--------------------------------------------------------------|
| participant contexts, CEL expressions, cached documents, schema validators                    | `scope`: `management-api:admin`                              |
| the resources of a participant context (`/v5/participants/<participant context id>/...`)    | `sub`: the participant context id, `scope`: `management-api:read management-api:write` |

## Participant Context

Create the participant context, with the DID of the participant as identity:

```http
POST <MANAGEMENT_URL>/v5/participants
Authorization: Bearer <admin token>
Content-Type: application/json

{
  "@context": ["https://w3id.org/edc/connector/management/v2"],
  "@type": "ParticipantContext",
  "@id": "<participant context id>",
  "identity": "did:web:<wallet host>:<participant>"
}
```

Store the STS client secret of the participant, from its [wallet registration](./wallet_deployment.md), in the vault
under an alias, e.g. `<participant context id>-sts-client-secret`. Then set the configuration of the participant
context:

```http
PUT <MANAGEMENT_URL>/v5/participants/<participant context id>/config
Authorization: Bearer <admin token>
Content-Type: application/json

{
  "@context": ["https://w3id.org/edc/connector/management/v2"],
  "@type": "ParticipantContextConfig",
  "entries": {
    "edc.participant.id": "did:web:<wallet host>:<participant>",
    "edc.dataspace.profiles": "http-dsp-profile-2025-1",
    "edc.iam.issuer.id": "did:web:<wallet host>:<participant>",
    "edc.iam.sts.oauth.client.id": "did:web:<wallet host>:<participant>",
    "edc.iam.sts.oauth.client.secret.alias": "<participant context id>-sts-client-secret",
    "edc.iam.sts.oauth.token.url": "https://<wallet host>/api/sts/token",
    "edc.callbacks": "[]"
  }
}
```

- `edc.dataspace.profiles`: `http-dsp-profile-2025-1` is the DSP 2025-1 profile that the MDS connectors speak. The DSP
  endpoint of the participant, which the counterparties address, is
  `<edc.dsp.callback.address>/<participant context id>/http-dsp-profile-2025-1`
- `edc.callbacks`: the event callbacks of the participant context, a JSON array; see [Observer](#observer)

## Policy Constraints

The MDS policy constraints (`Membership`, `ParticipantId`, `Group`, `EvaluationTime`, `ManualApproval`) are evaluated
by CEL expressions, registered once on the runtime: see [MDS Policy Constraints as CEL Expressions](./mds_cel_expressions.md).

With the `ManualApproval` expression, the provider negotiations whose contract policy has the constraint are held in
`REQUESTED` state, and approved or rejected with
`POST /v5/participants/<participant context id>/contractnegotiations/<id>/approve` (or `/reject`).

A policy definition can write the constraints with the compact terms of the MDS policy context:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2",
    "https://w3id.org/mobility-dataspace/2026/1/policy/context.jsonld"
  ],
  "@type": "PolicyDefinition",
  "policy": {
    "@type": "Set",
    "permission": [{
      "action": "use",
      "constraint": [{
        "@type": "AtomicConstraint",
        "leftOperand": "Group",
        "operator": "isAnyOf",
        "rightOperand": ["parking-operators", "transit-authorities"]
      }]
    }]
  }
}
```

Write the policies in the EDC management context, as above: the ODRL context bundled in EDC 1.0.0
(`http://www.w3.org/ns/odrl.jsonld`) maps the `neq` operator to a wrong IRI, so a `neq` constraint written in it is
rejected.

## Asset Semantic Validation

The MDS connector validates the properties of the assets against the [MDS vocabulary](../usage/mds_features/mds_vocabulary_semantics.md).
The control plane does the same with the JSON schema [`mds_asset_schema.json`](./mds_asset_schema.json), registered
through the Management API: cache it as a document, then bind it to the assets of the Management API v5.

```http
POST <MANAGEMENT_URL>/v5/cacheddocuments
Authorization: Bearer <admin token>
Content-Type: application/json

{
  "@context": ["https://w3id.org/edc/connector/management/v2"],
  "@type": "CachedDocument",
  "url": "https://w3id.org/mobility-dataspace/connector/schema/asset-compact-v1.json",
  "documentType": "JSON_SCHEMA",
  "pullStrategy": "NEVER",
  "content": { <the content of mds_asset_schema.json> }
}
```

```http
POST <MANAGEMENT_URL>/v5/schemavalidators
Authorization: Bearer <admin token>
Content-Type: application/json

{
  "@context": ["https://w3id.org/edc/connector/management/v2"],
  "@type": "SchemaValidatorRegistration",
  "version": "v5",
  "validatedType": "Asset",
  "schema": "https://w3id.org/mobility-dataspace/connector/schema/asset-compact-v1.json"
}
```

From then on, an asset whose properties don't follow the MDS vocabulary is rejected with `400 Bad Request`:

```json
{
  "@context": [
    "https://w3id.org/edc/connector/management/v2",
    "https://w3id.org/mobility-dataspace/connector/management/v1"
  ],
  "@type": "Asset",
  "properties": {
    "dct:title": "My Asset",
    "mobilitydcatap:mobilityTheme": {
      "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS",
      "mobilitydcatap-theme:data-content-sub-category": "AVAILABILITY_OF_CHARGING_POINTS_FOR_ELECTRIC_VEHICLES"
    }
  }
}
```

- **Compact form**: the control plane validates the request body as sent, before the JSON-LD expansion, so the schema
  expects the asset properties written with the prefixes of the MDS management context, as in the MDS documentation.
  Properties written as full IRIs or with other prefixes are rejected
- **Same rules as MDS**: the schema is derived from the one of the MDS semantic validator, and is kept in sync by the
  build (`./gradlew :extensions:semantic-validator:test -PupdateDocs`)
- **Dialect**: the schema validators of EDC 1.0.0 load only JSON Schema draft 2019-09, the dialect of
  `mds_asset_schema.json`. A schema of another dialect is registered without errors, but then every asset creation
  fails with `500 Internal Server Error` ([eclipse-edc/Connector#6398](https://github.com/eclipse-edc/Connector/issues/6398))

## Data Plane

The control plane has no data plane of its own: run the [MDS data plane](./data_plane_deployment.md) and register
it on the participant context, with the transfer types it logs at start:

```http
PUT <MANAGEMENT_URL>/v5/participants/<participant context id>/dataplanes
Authorization: Bearer <participant context token>
Content-Type: application/json

{
  "dataplaneId": "my-data-plane",
  "endpoint": "http://my-data-plane:8186/api/signaling/v1/dataflows",
  "profiles": ["HttpData-PULL", "HttpData-PUSH", "..."],
  "labels": [],
  "authorization": {
    "type": "oauth2_client_credentials",
    "tokenEndpoint": "https://my-authorization-server/token",
    "clientId": "<participant context id>",
    "clientSecret": "<control plane client secret>",
    "jwksUri": "https://my-authorization-server/.well-known/jwks.json"
  }
}
```

Then register the control plane on the data plane, with the participant context id as `controlplaneId` and the
signaling API of the control plane as `endpoint`, as described in
[Register the control plane on the data plane](./data_plane_deployment.md#register-the-control-plane-on-the-data-plane).

The data plane acts for one participant context: set `edc.participant.id` to the participant DID and
`edc.participant.context.id` to the participant context id.

## Observer

The observer runs in the MDS data plane, on the events the control plane sends to it: see
[Observer](../usage/mds_features/observer.md) and its [multi-participant control plane](../usage/mds_features/observer.md#multi-participant-control-plane)
section. On the control plane, set the callback in `edc.callbacks` of the participant context configuration, so that
the data plane gets only the events of its participant:

```json
"edc.callbacks": "[{\"uri\": \"http://my-data-plane:8181/api/observer/events\", \"events\": [\"contract.negotiation.finalized\", \"transfer.process.started\", \"transfer.process.terminated\", \"contract.agreement.retired\"], \"transactional\": true, \"authKey\": \"X-Api-Key\", \"authCodeId\": \"observer-callback-key\"}]"
```

The `authCodeId` is the vault alias of the callback key, resolved in the vault partition of the participant context.

On the data plane, `edc.dataplane.controlplane.participant.context.id` switches the observer to the Management API
v5 of the participant context, authorized with the tokens of the OAuth2 Token Exchange: see
[Usage with jwtlet](./data_plane_deployment.md#usage-with-jwtlet-multi-participant-control-plane).

## Known Caveats

- **Empty policies**: the Management API v5 rejects a contract request on an offer with no rule, so the offers of an
  MDS provider to an EDC consumer need a policy with at least a `use` permission
- **Contract requests**: the policy of a v5 contract request is the offer of the dataset, with `@type` `Offer` and the
  `assigner` (the provider id) and `target` (the asset id), which the catalog doesn't carry:
  ```json
  "policy": { "@id": "<offer id>", "@type": "Offer", "assigner": "<provider id>", "target": "<asset id>", "permission": [...] }
  ```
- **Agreement ids**: a contract agreement has a different local `@id` on the consumer and on the provider, the id
  they share is its `agreementId`
- **Observer vault folder**: the data planes of different participant contexts must not share a vault folder, since
  each stores its observer address under the same `observer-address` key
- **Observer of several participant contexts** on the same control plane, each with its own data plane: expected to
  work with the callbacks of each participant context, but not covered by the tests yet

## Verification

The end-to-end tests run the steps of this document against the `ghcr.io/eclipse-edc/controlplane` image, in both
directions (EDC consumer and MDS provider, MDS consumer and EDC provider), with the `vanilla-edc` tag:

```shell
./gradlew :tests:slowTests -Ptags=vanilla-edc
```

| Feature                                   | Tests                                                                                                  |
|-------------------------------------------|--------------------------------------------------------------------------------------------------------|
| Catalog, contract negotiation, transfers  | `ManagementApiTransferTest`                                                                            |
| S3, Azure Blob and Kafka transfers         | `S3DataSourceTest`, `S3DataSinkTest`, `AzureBlobStorageTransferTest`, `KafkaTransferTest`              |
| Manual contract negotiation approval      | `ContractNegotiationManualApprovalTest`                                                                |
| Contract agreement retirement             | `ContractRetirementTest`                                                                               |
| Observer                                  | `ObserverTest`                                                                                         |
| Policy constraints                        | `PolicyConstraintsTest`                                                                                |
| Asset semantic validation                 | `SemanticValidatorTest`                                                                                |

The control plane setup is in [`VanillaControlPlane`](../../tests/src/test/java/eu/dataspace/connector/tests/VanillaControlPlane.java).
