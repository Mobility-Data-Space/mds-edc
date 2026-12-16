# MDS Data Plane deployment

The MDS Data Plane is a runtime that runs the data transfers (HTTP, AWS S3, Azure Blob Storage, Kafka) separately from
the connector's control plane. It corresponds to the [`launchers/data-plane-standalone`](../../launchers/data-plane-standalone)
module and is published as the `data-plane-standalone` image.

The connector images still embed a data plane: a standalone data plane registers on the control plane next to it, and
the control plane picks one of the data planes that support the requested transfer type.

## How it works

The control plane and the data plane talk through the [Data Plane Signaling](https://github.com/eclipse-dataplane-signaling/dataplane-signaling)
protocol:

- the data plane registers itself on the control plane at start (`PUT <management-api>/v4/dataplanes`), with its
  signaling endpoint and the transfer types it supports
- the control plane calls the data plane signaling API (`<signaling-endpoint>/v1/dataflows/*`) to prepare, start,
  suspend, resume and terminate the data flows
- the data plane notifies the control plane signaling API (`<control-plane-signaling>/transfers/{id}/dataflow/*`)
  when a data flow is prepared, started, completed or failed

The data plane signaling API is implemented by the [Data Plane SDK](https://github.com/eclipse-dataplane-core/dataplane-sdk-java).
The SDK data flows are a view of the data plane ones, so the data flows are stored only in the data plane database.

Both directions are authorized with the `oauth2_client_credentials` profile: each side gets a token from an OAuth2
authorization server with the client credentials grant, and the other side verifies it against the server JWKS. The
token subject has to be the caller id:

| Caller        | OAuth2 client id                                    | Client secret                                          |
|---------------|-----------------------------------------------------|--------------------------------------------------------|
| Data plane    | the data plane id (`edc.component.id`)              | `edc.dataplane.signaling.oauth2.client.secret.alias`   |
| Control plane | the control plane id (`edc.dataplane.controlplane.id`) | `edc.dataplane.controlplane.oauth2.client.secret.alias` |

The control plane credentials are sent to the control plane with the data plane registration: the control plane needs
no OAuth2 configuration of its own.

The data plane also checks the `iss` and `aud` claims of the control plane tokens: `iss` has to be
`edc.dataplane.signaling.oauth2.issuer`, and `aud` has to contain `edc.dataplane.signaling.oauth2.audience` (the data
plane id by default). The client credentials request carries no audience, so the authorization server has to add it to
the tokens of the control plane client (e.g. with an audience mapper in Keycloak). The data plane accepts requests on a
data flow only from the control plane that created it.

## Prerequisites

- **PostgreSQL**: a dedicated database (or schema) for the data plane. The schema is migrated at boot.
- **HashiCorp Vault**: for the OAuth2 client secrets, the management API key, the transfer proxy keys and the secrets of
  the data addresses (e.g. the S3 credentials).
- **An OAuth2 authorization server** that issues JWTs whose `sub` claim is the client id with the client credentials
  grant, with the data plane audience in the control plane tokens, and exposes its JWKS.
- **The control plane** reachable from the data plane on its signaling and management APIs, and the data plane
  reachable from the control plane on its signaling API.

## Configuration

```properties
# Identification: the data plane id, that must not change across restarts
edc.component.id = my-data-plane
edc.participant.id = my_participant_id
edc.participant.context.id = my_participant_context_id

# API Endpoints
web.http.path = /api
web.http.port = 8181
web.http.public.path = /public
web.http.public.port = 8185
web.http.signaling.path = /api/signaling
web.http.signaling.port = 8186

# The data plane endpoints as reachable by the counterparties and by the control plane
edc.dataplane.api.public.baseurl = https://my-data-plane-address/public
edc.dataplane.signaling.endpoint = http://my-data-plane:8186/api/signaling

# Data Plane Signaling authorization
edc.dataplane.signaling.oauth2.token.url = https://my-authorization-server/token
edc.dataplane.signaling.oauth2.jwks.url = https://my-authorization-server/jwks
edc.dataplane.signaling.oauth2.issuer = https://my-authorization-server
edc.dataplane.signaling.oauth2.client.secret.alias = data-plane-client-secret

# Control plane
edc.dataplane.controlplane.id = my-control-plane
edc.dataplane.controlplane.oauth2.client.secret.alias = control-plane-client-secret
edc.dataplane.controlplane.signaling.url = http://my-connector:8186/api/signaling
edc.dataplane.controlplane.management.url = http://my-connector:8182/api/management
edc.dataplane.controlplane.management.auth.key.alias = management-api-key

# Transfer proxy (HTTP PULL) token keys
edc.transfer.proxy.token.verifier.publickey.alias = public-key
edc.transfer.proxy.token.signer.privatekey.alias = private-key

# Vault
edc.vault.hashicorp.url = http://vault:8200
edc.vault.hashicorp.token = root
edc.vault.hashicorp.folder = my-connector

# Postgres
edc.datasource.default.url = jdbc:postgresql://postgres:5432/dataplane?currentSchema=mds_edc_schema
edc.datasource.default.user = user
edc.datasource.default.password = password
edc.postgresql.migration.schema = mds_edc_schema
```

| Setting                                                 | Required | Description |
|---------------------------------------------------------|----------|-------------|
| `edc.component.id`                                      | yes      | Data plane id, also its OAuth2 client id. Keep it stable, or every restart registers a new data plane. |
| `edc.dataplane.signaling.endpoint`                      | no       | Base URL of the signaling API as reachable by the control plane, without `/v1/dataflows`. Defaults to `http://<edc.hostname>:<port><path>`. |
| `edc.dataplane.signaling.oauth2.token.url`              | yes      | Token endpoint of the OAuth2 authorization server. |
| `edc.dataplane.signaling.oauth2.jwks.url`               | yes      | JWKS of the OAuth2 authorization server. |
| `edc.dataplane.signaling.oauth2.issuer`                 | yes      | Expected `iss` claim of the control plane tokens: the issuer of the OAuth2 authorization server. |
| `edc.dataplane.signaling.oauth2.audience`               | no       | Expected `aud` claim of the control plane tokens. Defaults to the data plane id (`edc.component.id`). |
| `edc.dataplane.signaling.oauth2.client.secret.alias`    | yes      | Vault alias of the data plane client secret. |
| `edc.dataplane.controlplane.id`                         | yes      | Control plane id, also its OAuth2 client id. |
| `edc.dataplane.controlplane.oauth2.client.secret.alias` | yes      | Vault alias of the control plane client secret. |
| `edc.dataplane.controlplane.signaling.url`              | yes      | Base URL of the control plane signaling API (`web.http.signaling.*` on the connector). |
| `edc.dataplane.controlplane.management.url`             | no       | Base URL of the control plane management API: when set, the data plane registers itself at start, and doesn't start if the registration fails. When not set, register the data plane manually. |
| `edc.dataplane.controlplane.management.auth.key.alias`  | no       | Vault alias of the management API key. |

The data plane resolves the secrets referenced by the data addresses (e.g. the `keyName` of S3 and Azure, the OAuth2
`clientSecretKey` of HTTP sources) and the transfer proxy keys from its own vault: point it at the vault folder the
connector stores them in, as in the example.

As for the connector, the image selects the Postgres persistence and the HashiCorp Vault (`edc.feature.persistence=postgres`,
`edc.feature.vault=hashicorp`).

## Limitations

- Assets must carry their source in the `dataplaneMetadata` (assets created through the Management API do, as their
  `dataAddress` is copied there): the standalone data plane has no access to the asset index.
- The DataFlow and Data Source Management APIs stay on the connector.
- The [Observer](../usage/mds_features/observer.md#standalone-data-plane) runs in a single standalone data plane, that
  receives the connector events through a static callback.
