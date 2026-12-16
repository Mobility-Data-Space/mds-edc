# AWS MSK Support for Kafka-PULL Transfers Proposal

## Overview

This document proposes how to support **Amazon MSK** (Managed Streaming for Apache Kafka) as a provider-side broker for
`Kafka-PULL` transfers. The request comes from a new participant in the *Road Monitoring* use case and has been raised
several times before.

The proposal is to **extend the existing Kafka extension with a SASL/SCRAM credential mode** backed by AWS Secrets
Manager, keeping the transfer flow, the EDR shape and the consumer experience unchanged. A broader re-architecture of the
Kafka data plane (moving it out of the connector, in line with EDC 1.0 Data Plane Signaling) is worthwhile but is
**decoupled** from MSK support and tracked separately.

## Requirements

- A provider can offer a topic hosted on AWS MSK as a `Kafka` asset.
- Each transfer gets its own, individually revocable consumer credentials, scoped to the topic and a dedicated consumer
  group, exactly as today.
- Terminating the transfer revokes access.
- Consumers keep using a plain Apache Kafka client configured from `kafkaConsumerProperties` in the EDR: no AWS SDK,
  no AWS account required on the consumer side.
- Existing OIDC-based deployments (self-managed Kafka, Confluent Cloud) keep working unchanged.

## Current Scenario

The current flow ([docs](../usage/mds_transfer_modes/kafka.md)) relies on the broker trusting the provider's OIDC
provider (Keycloak):

1. `OpenIdConnectIdentityProvider` registers a new OIDC client per transfer (dynamic client registration) and resolves
   its `sub`.
2. `KafkaAccessControlLists` creates `READ` ACLs for `User:<sub>` on the topic and on a random consumer group.
3. `KafkaEndpointDataReferenceService` builds an EDR with `clientId`, `clientSecret`, `tokenEndpoint` and
   `kafkaConsumerProperties` (OAUTHBEARER JAAS config, hardcoded).
4. The consumer fetches tokens from Keycloak; the broker validates them through Keycloak's JWKS.
5. On termination, ACLs are deleted and the OIDC client is de-registered.

### Why this does not work on MSK

MSK brokers support three client authentication methods:
[IAM, SASL/SCRAM and mutual TLS](https://docs.aws.amazon.com/msk/latest/developerguide/kafka_apis_iam.html). The
`OAUTHBEARER` mechanism on MSK is only a
[transport for SigV4-signed IAM tokens](https://docs.aws.amazon.com/msk/latest/developerguide/configure-clients-for-iam-access-control.html),
not for tokens issued by an external OIDC provider (the
[OAuth support added in August 2026](https://aws.amazon.com/about-aws/whats-new/2026/08/amazon-msk-replicator-OAuth-support)
applies to MSK Replicator only). Step 4 is therefore impossible: the identity part of the flow must change, the rest
does not.

## Options

| | SASL/SCRAM + Kafka ACLs | IAM + STS temporary credentials | Mutual TLS + Kafka ACLs |
|---|---|---|---|
| Fits existing SPI (`IdentityProvider` / `AccessControlLists`) | Yes, new `IdentityProvider` only | No, IAM replaces ACLs | Partially |
| Consumer requirements | Plain Kafka client | `aws-msk-iam-auth` library | Client certificate handling |
| Credential lifetime | Until revoked (as today) | 1h (role chaining) to 12h max, no refresh path for Kafka EDRs | Until certificate expiry |
| Revocation | Delete ACLs + disassociate secret | Expiry / policy change | Delete ACLs; certificate stays valid until expiry |
| Provider cost / complexity | Secrets Manager + KMS key | IAM roles, session policies | AWS Private CA (expensive) |

**Recommendation: SASL/SCRAM.** It is the only option that keeps both the provider-side SPI and the consumer experience
intact.

## Proposed Solution

### Flow

```mermaid
sequenceDiagram
    participant Provider as Provider Data Plane
    participant SM as AWS Secrets Manager
    participant MSK as Amazon MSK
    participant Consumer as Consumer Data Plane
    participant App as Consumer App

    Consumer->>Provider: Transfer Request (Kafka-PULL)
    Provider->>Provider: Generate username + random password
    Provider->>SM: CreateSecret(AmazonMSK_<dataFlowId>, KMS CMK)
    Provider->>MSK: BatchAssociateScramSecret(clusterArn, secretArn)
    Provider->>MSK: Wait until association is active
    Provider->>MSK: CreateAcls(TOPIC READ, GROUP READ for User:<username>)
    Provider->>Consumer: EDR (kafkaConsumerProperties with SCRAM-SHA-512)
    Consumer->>App: Forward EDR
    App->>MSK: Subscribe(topic), Poll() via SASL_SSL / SCRAM-SHA-512

    Note over Provider: Termination
    Provider->>MSK: DeleteAcls(User:<username>)
    Provider->>MSK: BatchDisassociateScramSecret
    Provider->>SM: DeleteSecret
```

### Changes

1. **Make the EDR builder auth-agnostic.** `Credentials` and the JAAS line in `KafkaEndpointDataReferenceService` are
   hardcoded to OAUTHBEARER. Introduce a credential mode that contributes its own SASL properties to
   `kafkaConsumerProperties`. `clientId` / `clientSecret` / `tokenEndpoint` stay in the EDR for the OIDC mode only;
   `kafkaConsumerProperties` becomes the documented consumer contract.
2. **Add a SCRAM `IdentityProvider`** with an MSK backend (Secrets Manager + `BatchAssociateScramSecret`). Credential
   metadata (secret ARN, username) is stored in the vault per data flow, as the OIDC variant does today.
3. **Reuse `KafkaAccessControlLists` as is.** The admin client connects to MSK as a SCRAM super user, whose properties
   stay in the vault entry referenced by `kafkaAdminPropertiesKey`.
4. **Select the mode from the asset's DataAddress**, e.g.:

   ```json
   {
     "type": "Kafka",
     "topic": "road-events",
     "kafka.bootstrap.servers": "b-1.cluster.xxxx.kafka.eu-central-1.amazonaws.com:9196",
     "kafka.security.protocol": "SASL_SSL",
     "kafka.sasl.mechanism": "SCRAM-SHA-512",
     "mskClusterArn": "arn:aws:kafka:eu-central-1:123456789012:cluster/...",
     "mskSecretKmsKeyId": "arn:aws:kms:eu-central-1:123456789012:key/...",
     "kafkaAdminPropertiesKey": "kafka-admin-properties"
   }
   ```

   AWS credentials for the provider connector come from the standard AWS credential chain, as for the S3 data plane.

Because SCRAM is not AWS-specific, a second backend using the Kafka Admin API (`alterUserScramCredentials`) would also
cover self-managed Kafka clusters without OIDC. This is optional and out of scope for the first iteration.

### Provider prerequisites

- MSK cluster with SASL/SCRAM authentication enabled (it can coexist with IAM).
- `allow.everyone.if.no.acl.found=false` in the cluster configuration.
- A customer-managed KMS key for SCRAM secrets (MSK rejects secrets encrypted with the default AWS key).
- Network reachability for consumers: MSK public access or PrivateLink / multi-VPC connectivity. For cross-company
  consumers this is often the real blocker and must be clarified early.
- An IAM identity for the connector allowed to manage `AmazonMSK_*` secrets, use the KMS key and call
  `kafka:BatchAssociateScramSecret` / `kafka:BatchDisassociateScramSecret` on the cluster.

### Points to verify

- Secret association is asynchronous: confirm the expected latency and how to poll it before delivering the EDR.
- Per-cluster quota of associated SCRAM secrets, which bounds the number of concurrent transfers.
- Behaviour of already established consumer connections after ACL deletion and secret disassociation.

## Testing

- Unit and integration tests with Testcontainers Kafka configured for SCRAM, with Secrets Manager / MSK API calls
  mocked (LocalStack MSK is a paid feature).
- At least one end-to-end run against a real MSK cluster in an AWS test account before release. We could also think about setting a stable environment for this test.

## Relation to the Kafka Data Plane Architecture

A full redesign was considered. With EDC 1.0, data planes are meant to run as separate services driven by Data Plane
Signaling, and the long-term goal for MDS is to minimise connector-specific extensions. The Kafka data plane is a natural
candidate to be moved out of the connector.

That redesign changes **packaging**, not the participants' way of working, and MSK support does not depend on it.
Coupling the two would delay MSK without benefit. The SCRAM mode is designed behind the existing SPI so it moves along
with the rest of the Kafka data plane if and when it is extracted.

