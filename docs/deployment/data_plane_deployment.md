# MDS Data Plane deployment

The MDS Data Plane is a runtime that runs the data transfers (HTTP, AWS S3, Azure Blob Storage, Kafka) separately from
the connector's control plane. It corresponds to the [`launchers/data-plane-standalone`](../../launchers/data-plane-standalone)
module and is published as the `data-plane-standalone` image.

The connector images still embed a data plane: a standalone data plane registers on the control plane next to it, and
the control plane picks one of the data planes that support the requested transfer type.

## How it works

The control plane and the data plane talk through the [Data Plane Signaling](https://github.com/eclipse-dataplane-signaling/dataplane-signaling)
protocol:

- the data plane is registered on the control plane, with its signaling endpoint and the transfer types it supports:
  by itself at start (`PUT <management-api>/v4/dataplanes`), when `edc.dataplane.controlplane.registration.enabled`
  is set, or manually
- the control plane calls the data plane signaling API (`<signaling-endpoint>/v1/dataflows/*`) to prepare, start,
  suspend, resume and terminate the data flows
- the data plane notifies the control plane signaling API (`<control-plane-signaling>/transfers/{id}/dataflow/*`)
  when a data flow is prepared, started, completed or failed

The data plane signaling API is implemented by the [Data Plane SDK](https://github.com/eclipse-dataplane-core/dataplane-sdk-java).
The SDK data flows are a view of the data plane ones, so the data flows are stored only in the data plane database.

Both directions are authorized with the same profile, chosen by `edc.dataplane.signaling.authorization`:
`oauth2_client_credentials` (the default) or `oauth2_token_exchange`.

### `oauth2_client_credentials`

Each side gets a token from an OAuth2 authorization server with the client credentials grant, and the other side
verifies it against the server JWKS. The token subject has to be the caller id:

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

### `oauth2_token_exchange`

Each side exchanges its workload credential (e.g. a projected Kubernetes ServiceAccount token) for a token at an OAuth2
Token Exchange (RFC 8693) broker, like [jwtlet](https://github.com/eclipse-cfm/jwtlet), and the other side verifies it
against the broker JWKS. No client secret is involved. The token subject (the `resource` it speaks for) has to be the
caller id:

| Caller        | Resource                                               | Workload credential                                              |
|---------------|--------------------------------------------------------|------------------------------------------------------------------|
| Data plane    | the data plane id (`edc.component.id`)                 | `edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath`  |
| Control plane | the control plane id (`edc.dataplane.controlplane.id`) | `edc.dps.oauth2.tokenexchange.subjecttokenpath` on the control plane |

The data plane sends the broker token endpoint, issuer and JWKS, the control plane resource and the audience to the
control plane with the registration. The control plane has to be configured with the scope it requests
(`edc.dps.oauth2.tokenexchange.scope`), as it requires the tokens to carry one, and with its workload credential.

The data plane checks the `iss` claim of the control plane tokens against `edc.dataplane.signaling.oauth2.issuer`, and
`aud` against `edc.dataplane.signaling.oauth2.audience`, that defaults to the broker-wide audience
`edc.dataplane.signaling.oauth2.tokenexchange.audience` (`edcv` by default), requested by both sides.

## Prerequisites

- **PostgreSQL**: a dedicated database (or schema) for the data plane. The schema is migrated at boot.
- **HashiCorp Vault**: for the OAuth2 client secrets, the management API key, the transfer proxy keys and the secrets of
  the data addresses (e.g. the S3 credentials).
- **An OAuth2 authorization server** that issues JWTs whose `sub` claim is the client id with the client credentials
  grant, with the data plane audience in the control plane tokens, and exposes its JWKS. With `oauth2_token_exchange`,
  a token exchange broker (e.g. jwtlet) that lets the data plane speak for its id and the control plane for its id.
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
edc.dataplane.controlplane.registration.enabled = true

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
| `edc.dataplane.signaling.authorization`                 | no       | Signaling authorization profile: `oauth2_client_credentials` (default) or `oauth2_token_exchange`. |
| `edc.dataplane.signaling.oauth2.jwks.url`               | yes      | JWKS of the OAuth2 authorization server (or token exchange broker). |
| `edc.dataplane.signaling.oauth2.issuer`                 | yes      | Expected `iss` claim of the control plane tokens: the issuer of the OAuth2 authorization server (or token exchange broker). |
| `edc.dataplane.signaling.oauth2.audience`               | no       | Expected `aud` claim of the control plane tokens. Defaults to the data plane id (`edc.component.id`), to `edc.dataplane.signaling.oauth2.tokenexchange.audience` with `oauth2_token_exchange`. |
| `edc.dataplane.signaling.oauth2.token.url`              | `oauth2_client_credentials` | Token endpoint of the OAuth2 authorization server. |
| `edc.dataplane.signaling.oauth2.client.secret.alias`    | `oauth2_client_credentials` | Vault alias of the data plane client secret. |
| `edc.dataplane.signaling.oauth2.tokenexchange.url`      | `oauth2_token_exchange` | Token exchange endpoint of the broker (e.g. jwtlet `/token`), used by data plane and control plane. |
| `edc.dataplane.signaling.oauth2.tokenexchange.scope`    | `oauth2_token_exchange` | Scope requested by the data plane to the broker: the control plane requires the tokens to carry one. |
| `edc.dataplane.signaling.oauth2.tokenexchange.audience` | no       | Audience requested by the data plane to the broker. Defaults to `edcv`. |
| `edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath` | no | File of the data plane workload credential. Defaults to `/var/run/secrets/kubernetes.io/serviceaccount/token`. |
| `edc.dataplane.controlplane.id`                         | yes      | Control plane id: its OAuth2 client id, or the resource its tokens speak for with `oauth2_token_exchange`. |
| `edc.dataplane.controlplane.oauth2.client.secret.alias` | `oauth2_client_credentials` | Vault alias of the control plane client secret. |
| `edc.dataplane.controlplane.signaling.url`              | yes      | Base URL of the control plane signaling API (`web.http.signaling.*` on the connector). |
| `edc.dataplane.controlplane.management.url`             | no       | Base URL of the control plane management API, without version. Required by the registration and by the observer. |
| `edc.dataplane.controlplane.management.auth.key.alias`  | no       | Vault alias of the management API key. |
| `edc.dataplane.controlplane.registration.enabled`       | no       | When `true`, the data plane registers itself at start (`PUT <management.url>/v4/dataplanes`), and doesn't start if the registration fails. Otherwise register the data plane manually. Defaults to `false`. |
| `edc.dataplane.controlplane.participant.context.id`     | no       | Participant context the data plane acts for on a multi-participant control plane: when set, the [Observer](../usage/mds_features/observer.md#multi-participant-control-plane) uses the management API v5 on its resources, see [Usage with jwtlet](#usage-with-jwtlet-multi-participant-control-plane). Leave it unset with the MDS connector. |

The data plane resolves the secrets referenced by the asset data addresses (e.g. the `keyName` of S3 and Azure, the
`secretName` and OAuth2 `clientSecretKey` of HTTP sources) and the transfer proxy keys from its own vault: point it at
the vault folder the connector stores them in, as in the example. The secrets of a destination are never resolved from
the vault: the consumer sends them inline in the destination data address.

As for the connector, the image selects the Postgres persistence and the HashiCorp Vault (`edc.feature.persistence=postgres`,
`edc.feature.vault=hashicorp`).

## Usage with jwtlet (multi-participant control plane)

A multi-participant control plane exposes the management API v5, on the resources of each participant context
(`<management-api>/v5/participants/<participant context id>/...`), and authorizes it only with JWTs whose `sub` is the
participant context: the management API key is not accepted. On Kubernetes these tokens are issued by
[jwtlet](https://github.com/eclipse-cfm/jwtlet), an OAuth2 Token Exchange (RFC 8693) service: the data plane presents
its Kubernetes ServiceAccount token and gets a token for the participant context it acts for.

This applies to the [Observer](../usage/mds_features/observer.md#multi-participant-control-plane), the only data plane
component that calls the management API, and to the Data Plane Signaling, with the
[`oauth2_token_exchange`](#oauth2_token_exchange) profile: the data plane gets its tokens for its own id, and the control
plane for its id.
The automatic registration uses the management API v4 with the API key: keep it disabled, and register the data plane
manually, if the control plane doesn't offer it.

### Complete configuration

The whole data plane configuration, observer included. As environment variables, write the keys in upper case with
`_` instead of `.` (e.g. `EDC_DATAPLANE_CONTROLPLANE_PARTICIPANT_CONTEXT_ID`).

```properties
# Identification: the data plane id, that must not change across restarts
edc.component.id = my-data-plane
edc.participant.id = my_participant_id
edc.participant.context.id = my_participant_context_id

# API Endpoints (the observer events are received on the default one: <web.http.path>/observer/events)
web.http.path = /api
web.http.port = 8181
web.http.public.path = /public
web.http.public.port = 8185
web.http.signaling.path = /api/signaling
web.http.signaling.port = 8186

# The data plane endpoints as reachable by the counterparties and by the control plane
edc.dataplane.api.public.baseurl = https://my-data-plane-address/public
edc.dataplane.signaling.endpoint = http://my-data-plane:8186/api/signaling

# Data Plane Signaling authorization, with the jwtlet token exchange
edc.dataplane.signaling.authorization = oauth2_token_exchange
edc.dataplane.signaling.oauth2.jwks.url = http://jwtlet.my-namespace.svc.cluster.local:8080/.well-known/jwks.json
edc.dataplane.signaling.oauth2.issuer = http://jwtlet.my-namespace.svc.cluster.local:8080
edc.dataplane.signaling.oauth2.tokenexchange.url = http://jwtlet.my-namespace.svc.cluster.local:8080/token
edc.dataplane.signaling.oauth2.tokenexchange.scope = mds-data-plane-signaling
edc.dataplane.signaling.oauth2.tokenexchange.audience = edcv
edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath = /var/run/secrets/jwtlet/token

# Control plane
edc.dataplane.controlplane.id = my-control-plane
edc.dataplane.controlplane.signaling.url = http://my-control-plane:8186/api/signaling
edc.dataplane.controlplane.management.url = http://my-control-plane:8182/api/management

# Control plane participant context: switches the observer to the management API v5
edc.dataplane.controlplane.participant.context.id = my_control_plane_participant_context_id

# jwtlet token exchange, authorizes the observer calls to the management API v5
edc.dataplane.controlplane.management.tokenexchange.url = http://jwtlet.my-namespace.svc.cluster.local:8080/token
edc.dataplane.controlplane.management.tokenexchange.scope = mds-data-plane
edc.dataplane.controlplane.management.tokenexchange.audience = edcv
edc.dataplane.controlplane.management.tokenexchange.subjecttokenpath = /var/run/secrets/jwtlet/token

# Observer
edc.mds.observer.id = did:web:observer.example.com
edc.mds.observer.url = https://observer.example.com/api/dsp
edc.mds.observer.dataset.id = event-sink
edc.mds.observer.profile = dataspace-protocol-http:2025-1
edc.mds.observer.transfer.profile = HttpData-PULL
edc.mds.observer.retry.interval = PT30S

# Observer events callback from the control plane
edc.mds.observer.callback.auth.key = X-Api-Key
edc.mds.observer.callback.auth.code.alias = observer-callback-key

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

| Setting                                                                | Required | Description |
|------------------------------------------------------------------------|----------|-------------|
| `edc.component.id`                                                     | yes      | Data plane id, also its OAuth2 client id. Keep it stable, or every restart registers a new data plane. |
| `edc.participant.id`                                                   | yes      | Participant id. |
| `edc.participant.context.id`                                           | yes      | The data plane's own participant context id, required by its database migration. Must never change. |
| `web.http.*`                                                           | yes      | Ports and paths of the default, public and signaling APIs. |
| `edc.dataplane.api.public.baseurl`                                     | yes      | Public API URL as reachable by the counterparties. |
| `edc.dataplane.signaling.endpoint`                                     | no       | Base URL of the signaling API as reachable by the control plane, without `/v1/dataflows`. Defaults to `http://<edc.hostname>:<port><path>`. |
| `edc.dataplane.signaling.authorization`                                | yes      | `oauth2_token_exchange`, to authorize the signaling with jwtlet tokens. |
| `edc.dataplane.signaling.oauth2.jwks.url`                              | yes      | JWKS of jwtlet (`<issuer>/.well-known/jwks.json`). |
| `edc.dataplane.signaling.oauth2.issuer`                                | yes      | The jwtlet `issuer` setting, expected `iss` claim of the control plane signaling tokens. |
| `edc.dataplane.signaling.oauth2.audience`                              | no       | Expected `aud` claim of the control plane signaling tokens. Defaults to `edc.dataplane.signaling.oauth2.tokenexchange.audience`. |
| `edc.dataplane.signaling.oauth2.tokenexchange.url`                     | yes      | Token endpoint of jwtlet, for the signaling tokens of both data plane and control plane. |
| `edc.dataplane.signaling.oauth2.tokenexchange.scope`                   | yes      | Scope requested to jwtlet for the data plane signaling tokens, granted to the data plane ServiceAccount for the data plane id. |
| `edc.dataplane.signaling.oauth2.tokenexchange.audience`                | no       | Audience requested to jwtlet by both sides: its `token.audience`, or one of the `audiences` of the resource mapping. Defaults to `edcv`. |
| `edc.dataplane.signaling.oauth2.tokenexchange.subjecttokenpath`        | no       | File of the ServiceAccount token projected with the jwtlet `token.client_audience`. Defaults to `/var/run/secrets/kubernetes.io/serviceaccount/token`. |
| `edc.dataplane.controlplane.id`                                        | yes      | Control plane id, the resource the control plane signaling tokens speak for. |
| `edc.dataplane.controlplane.signaling.url`                             | yes      | Base URL of the control plane signaling API. |
| `edc.dataplane.controlplane.management.url`                            | yes      | Base URL of the control plane management API, without version: the observer calls `<url>/v5/participants/<participant context id>/...`. |
| `edc.dataplane.controlplane.registration.enabled`                      | no       | Automatic registration through the management API v4 with the API key (`edc.dataplane.controlplane.management.auth.key.alias`). Keep it `false` (the default) when the control plane offers only the v5 one, and register the data plane manually. |
| `edc.dataplane.controlplane.participant.context.id`                    | yes      | Participant context the data plane acts for on the control plane. The observer ignores the events of the other participant contexts. |
| `edc.dataplane.controlplane.management.tokenexchange.url`              | yes      | Token endpoint of jwtlet (`/token` on its token exchange port). |
| `edc.dataplane.controlplane.management.tokenexchange.scope`            | yes      | Scope requested to jwtlet, granted to the data plane ServiceAccount in its resource mapping, and mapped to the `management-api:catalog:read management-api:negotiations:read management-api:negotiations:write management-api:agreements:read management-api:transfers:read management-api:transfers:write` scopes. |
| `edc.dataplane.controlplane.management.tokenexchange.audience`         | no       | Audience requested to jwtlet: its `token.audience`, or one of the `audiences` of the resource mapping. Defaults to `edcv`. |
| `edc.dataplane.controlplane.management.tokenexchange.subjecttokenpath` | no       | File of the ServiceAccount token projected with the jwtlet `token.client_audience`. Defaults to `/var/run/secrets/kubernetes.io/serviceaccount/token`, whose audience jwtlet rejects. |
| `edc.mds.observer.id`                                                  | yes      | Participant id of the observer connector. |
| `edc.mds.observer.url`                                                 | yes      | DSP protocol URL of the observer connector. |
| `edc.mds.observer.dataset.id`                                          | yes      | Dataset id of the observer's event-sink offer. |
| `edc.mds.observer.profile`                                             | yes      | DSP communication profile. |
| `edc.mds.observer.transfer.profile`                                    | yes      | Transfer profile of the observer channel. |
| `edc.mds.observer.retry.interval`                                      | no       | Base retry interval (ISO-8601) of the failed event dispatches, doubled on each failure up to 1 h. Defaults to `PT30S`. |
| `edc.mds.observer.callback.auth.key`                                   | no       | Header carrying the key of the control plane callback, as `edc.callback.<id>.auth.key` on the control plane. Defaults to `X-Api-Key`. |
| `edc.mds.observer.callback.auth.code.alias`                            | yes      | Vault alias of the callback key, the secret of `edc.callback.<id>.auth.codeid` on the control plane. |
| `edc.transfer.proxy.token.verifier.publickey.alias`                    | yes      | Vault alias of the public key that verifies the transfer proxy (HTTP PULL) tokens. |
| `edc.transfer.proxy.token.signer.privatekey.alias`                     | yes      | Vault alias of the private key that signs the transfer proxy (HTTP PULL) tokens. |
| `edc.vault.hashicorp.*`                                                | yes      | HashiCorp Vault URL, token and folder: the folder the connector stores the data address secrets in. |
| `edc.datasource.default.*`, `edc.postgresql.migration.schema`          | yes      | Postgres database and schema of the data plane, migrated at boot. |

The vault folder has to hold, under these aliases:

| Alias (as in the example)       | Secret |
|---------------------------------|--------|
| `observer-callback-key`         | Key of the control plane observer callback |
| `public-key`, `private-key`     | Transfer proxy token key pair |

The control plane needs the `data-plane-signaling-oauth2-token-exchange` module (in the EDC control plane BOM) with
`edc.dps.oauth2.tokenexchange.scope` (the scope of its signaling tokens, granted to its ServiceAccount for the control
plane id) and `edc.dps.oauth2.tokenexchange.subjecttokenpath`.

The data plane doesn't start if `management.tokenexchange.url` or `management.tokenexchange.scope` is missing while
`edc.dataplane.controlplane.participant.context.id` is set. A failed exchange fails the observer call, logged by the
data plane. Run a single data plane with the observer: every one would negotiate with the observer at start.

## Limitations

- Assets must carry their source in the `dataplaneMetadata` (assets created through the Management API do, as their
  `dataAddress` is copied there): the standalone data plane has no access to the asset index.
- The DataFlow and Data Source Management APIs stay on the connector.
- The [Observer](../usage/mds_features/observer.md#standalone-data-plane) runs in a single standalone data plane, that
  receives the connector events through a static callback.
