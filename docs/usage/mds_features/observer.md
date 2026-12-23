# Observer

The Observer feature enables a participant connector to automatically establish a contractual channel to a designated
observer at startup, then dispatch CloudEvents-compliant notifications to that observer whenever relevant dataspace events occur.

The feature involves two distinct roles:

- **Observer** — a connector that exposes an event-sink HTTP endpoint and receives event notifications
- **Participant** — a connector configured to negotiate with the observer and forward events to it

## How It Works

1. At startup, the participant connector fetches the observer's catalog and initiates a contract negotiation for the observer's event-sink dataset.
2. Once the negotiation reaches `FINALIZED`, a transfer process is started using the configured transfer profile.
3. When the transfer reaches `STARTED`, the data address (endpoint URL and authorization token) delivered by the observer is stored in the vault.
4. From that point on, every qualifying event is serialized as a CloudEvent and POSTed to the observer endpoint.

The feature is **idempotent**: if a finalized negotiation with the observer already exists at startup, no new negotiation is initiated.

Events are dispatched using a **store-and-forward** mechanism to avoid event loss: every qualifying event is persisted to a store before any delivery attempt is made. A background retry job with exponential backoff re-attempts delivery of any events that could not be dispatched immediately.

---

## Observer Setup

The observer connector must create a data offer that exposes its event-sink endpoint. The offer's data address points to 
the HTTP endpoint that will receive events, protected by an API key stored in the vault.

### 1. Store the API Key in the Vault

Before creating the offer, add the API key that protects your event endpoint to the vault. The secret value must be wrapped in a `content` field:

```bash
vault kv put secret/observer-api-key content='your-api-key-value'
```

### 2. Create the Event-Sink Offer

**Endpoint:** `POST /v4/assets`

**Headers:**

```
X-Api-Key: YourApiKey
Content-Type: application/json
```

**Request Body:**

```json
{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "Asset",
  "@id": "event-sink",
  "properties": {},
  "dataAddress": {
    "type": "HttpData",
    "baseUrl": "https://observer.example.com/api/v1/events",
    "method": "POST",
    "proxyBody": "true",
    "authKey": "X-Api-Key",
    "secretName": "observer-api-key"
  }
}
```

**Replace:**

- `https://observer.example.com/api/v1/events` — your mds-observer endpoint
- `observer-api-key` — the vault key containing the API key

The asset `@id` (`event-sink` in the example) is the **dataset ID** that must be communicated to participant connectors so they can identify the correct offer in the catalog.

### 3. Create a Contract Definition

Create a policy and contract definition that allows participant connectors to negotiate access to the event-sink asset. 
The policy requirements depend on your dataspace setup (DAPS or DCP).

---

## Participant Configuration

The participant connector requires five configuration properties to enable the observer feature. If any property is missing, the feature is disabled at startup with a warning log.

| Property                              | Description                                                                                    | Default  | Example                                |
|---------------------------------------|-----------------------------------------------------------------------------------------------|----------|----------------------------------------|
| `edc.mds.observer.id`                 | Participant ID of the observer connector                                                       | —        | `did:web:observer.example.com`         |
| `edc.mds.observer.url`                | DSP protocol URL of the observer connector                                                     | —        | `https://observer.example.com/api/dsp` |
| `edc.mds.observer.dataset.id`         | Dataset ID of the observer's event-sink offer                                                  | —        | `event-sink`                           |
| `edc.mds.observer.profile`            | DSP communication profile                                                                      | —        | `dataspace-protocol-http:2025-1`       |
| `edc.mds.observer.transfer.profile`   | Transfer profile for the observer channel                                                      | —        | `HttpData-PULL`                        |
| `edc.mds.observer.retry.interval`     | Base retry interval (ISO-8601) for failed event dispatches; doubled on each failure up to 1 h | `PT30S`  | `PT1M`                                 |

### Example: `config.properties`

```properties
edc.mds.observer.id=did:web:observer.example.com
edc.mds.observer.url=https://observer.example.com/api/dsp
edc.mds.observer.dataset.id=event-sink
edc.mds.observer.profile=dataspace-protocol-http:2025-1
edc.mds.observer.transfer.profile=HttpData-PULL
# optional – default is PT30S
edc.mds.observer.retry.interval=PT30S
```

### Example: Environment Variables

```bash
EDC_MDS_OBSERVER_ID=did:web:observer.example.com
EDC_MDS_OBSERVER_URL=https://observer.example.com/api/dsp
EDC_MDS_OBSERVER_DATASET_ID=event-sink
EDC_MDS_OBSERVER_PROFILE=dataspace-protocol-http:2025-1
EDC_MDS_OBSERVER_TRANSFER_PROFILE=HttpData-PULL
# optional – default is PT30S
EDC_MDS_OBSERVER_RETRY_INTERVAL=PT30S
```

### Standalone Data Plane

The observer runs in the data plane. With the embedded data plane (the connector images) the configuration above, set
on the connector, is all it needs. With a [standalone data plane](../../deployment/data_plane_deployment.md), set it on
the data plane instead, and not on the connector, or every event is dispatched twice:

- the data plane negotiates and starts the transfer with the observer through the connector management API
  (`edc.dataplane.controlplane.management.url` and `edc.dataplane.controlplane.management.auth.key.alias`);
- the connector sends its events to the data plane through a static callback, authenticated by a key both read from
  the vault.

On the connector:

```properties
edc.callback.observer.uri=http://my-data-plane:8181/api/observer/events
edc.callback.observer.events=contract.negotiation.finalized,transfer.process.started,transfer.process.terminated,contract.agreement.retired
edc.callback.observer.transactional=true
edc.callback.observer.auth.key=X-Api-Key
edc.callback.observer.auth.codeid=observer-callback-key
```

On the data plane, next to the `edc.mds.observer.*` properties:

| Property                                    | Description                                                                                   | Default     |
|---------------------------------------------|-----------------------------------------------------------------------------------------------|-------------|
| `edc.mds.observer.callback.auth.key`        | Header that carries the callback key, as `edc.callback.observer.auth.key`                     | `X-Api-Key` |
| `edc.mds.observer.callback.auth.code.alias` | Vault alias of the callback key, whose value is the secret of `edc.callback.observer.auth.codeid` | —           |

The callback is `transactional`: it runs in the transaction of the connector state change (e.g. a negotiation
finalized), that fails if the data plane doesn't store the event, so that no event is lost while the data plane is
unreachable, at the cost of holding back the connector until it is back. With a non-transactional callback the
connector isn't held back, but the events emitted while the data plane is down are lost.

Run a single data plane with the observer: every one of them would negotiate with the observer at start.

#### Multi-participant Control Plane

On a multi-participant control plane, the data plane acts for a participant context of the control plane, set with
`edc.dataplane.controlplane.participant.context.id`. With it, the observer:

- uses the management API v5 on the resources of the participant context
  (`<management-api>/v5/participants/<participant context id>/...`) instead of the v4 one;
- authorizes its calls with a token obtained from [jwtlet](https://github.com/eclipse-cfm/jwtlet) through an OAuth2
  Token Exchange (RFC 8693): it presents its workload credential, a projected Kubernetes ServiceAccount token, and gets
  a JWT whose `sub` is the participant context. The management API key is not used.

The data plane publishes every event it receives: the control plane must send it only the events of its participant
context. Set the callback in the participant context configuration (`edc.callbacks`), not as a static callback
(`edc.callback.<id>.*`), which would get the events of all the participant contexts:

```json
"edc.callbacks": "[{\"uri\": \"http://my-data-plane:8181/api/observer/events\", \"events\": [\"contract.negotiation.finalized\", \"transfer.process.started\", \"transfer.process.terminated\", \"contract.agreement.retired\"], \"transactional\": true, \"authKey\": \"X-Api-Key\", \"authCodeId\": \"observer-callback-key\"}]"
```

Without it the observer uses the management API v4, as with the MDS connector.

See [Usage with jwtlet](../../deployment/data_plane_deployment.md#usage-with-jwtlet-multi-participant-control-plane)
for the configuration of the data plane.

---

## Dispatched Events

Events are dispatched as [CloudEvents 1.0](https://cloudevents.io/) JSON payloads via `POST` to the observer endpoint. Each event uses `Content-Type: application/json` and the configured authorization header.
Please refer to the [json-schema](https://mobility-data-space.github.io/mds-observer/schemas/v1/event-envelope.json) for the full schema.

### Event Envelope

Every dispatched event is wrapped in a CloudEvents 1.0 envelope:

```json
{
  "specversion": "1.0",
  "id": "<random-uuid>",
  "source": "<participant-identity>",
  "type": "<event-type>",
  "time": "<ISO-8601-utc-timestamp>",
  "datacontenttype": "application/json",
  "data": { }
}
```

| Field             | Value                                               |
|-------------------|-----------------------------------------------------|
| `specversion`     | `"1.0"` (fixed)                                     |
| `id`              | Random UUID generated per event                     |
| `source`          | Identity of the dispatching participant connector   |
| `type`            | Event-specific type string (see below)              |
| `time`            | UTC timestamp of when the event was stored          |
| `datacontenttype` | `"application/json"` (fixed)                        |

### Event Types

Three dataspace event types trigger a notification to the observer.

Events are dispatched regardless of whether the participant acts as **provider** or **consumer**. When both parties
of an exchange have the observer configured, the observer receives one event from each of them; the two can be told
apart by the envelope's `source` field and share the same contract agreement id.

#### ContractNegotiationFinalized

**CloudEvent type:** `org.eclipse.edc.ContractNegotiationFinalized`

Dispatched when a contract negotiation reaches `FINALIZED` state, provided the resulting contract agreement's provider is **not** the observer connector itself (see [Filtering](#filtering)).

**`data` payload:**

```json
{
  "contractNegotiationId": "neg-1",
  "counterPartyAddress": "https://consumer.example.com/dsp",
  "counterPartyId": "did:web:consumer.example.com",
  "protocol": "dataspace-protocol-http:2025-1",
  "contractAgreement": {
    "id": "agr-1",
    "providerId": "did:web:provider.example.com",
    "consumerId": "did:web:consumer.example.com",
    "assetId": "asset-1",
    "contractSigningDate": 1721469600,
    "policy": { }
  }
}
```

The example above is dispatched by the provider. `counterPartyId` and `counterPartyAddress` are relative to the
dispatching participant (on the consumer side they identify the provider), while `contractAgreement.providerId` and
`contractAgreement.consumerId` are the same on both sides.

#### TransferProcessStarted

**CloudEvent type:** `org.eclipse.edc.TransferProcessStarted`

Dispatched when a transfer process reaches `STARTED` state, provided the contract agreement for that transfer does not have the observer connector as provider (see [Filtering](#filtering)).

**`data` payload:**

```json
{
  "transferProcessId": "tp-1",
  "assetId": "asset-1",
  "type": "PROVIDER",
  "contractId": "agr-1",
  "protocol": "dataspace-protocol-http:2025-1"
}
```

`type` is the role of the dispatching participant in the transfer: `PROVIDER` or `CONSUMER`. `transferProcessId` is
the local id of the transfer on the dispatching participant, so it differs between the provider and consumer events
of the same transfer, while `contractId` is shared.

#### ContractAgreementRetired

**CloudEvent type:** `eu.dataspace.mds.ContractAgreementRetired`

Dispatched whenever a contract agreement is retired. No filtering is applied — every retirement event is forwarded unconditionally.
The event is dispatched by the participant that retires the agreement (typically the provider).

**`data` payload:**

```json
{
  "contractAgreementId": "agr-1"
}
```

### Filtering

`ContractNegotiationFinalized` and `TransferProcessStarted` events are suppressed when they originate from the observer channel setup itself, to avoid re-forwarding the internal contracts the participant negotiated with the observer:

- **ContractNegotiationFinalized**: suppressed when the contract agreement's `providerId` equals `edc.mds.observer.id`.
- **TransferProcessStarted**: suppressed when the contract agreement (looked up by the transfer's `contractId`) has a `providerId` equal to `edc.mds.observer.id`. If the agreement is not found, the event is forwarded.

`ContractAgreementRetired` events are never suppressed.

---

## Event Reliability: Store and Retry

To prevent event loss when the observer endpoint is temporarily unreachable, events are handled through a **store-and-forward** pipeline:

1. When a qualifying dataspace event occurs, the participant serialises it as a CloudEvent envelope and **persists it to an internal store** before attempting any delivery.
2. A `DispatchObserverEvent` subscriber immediately tries to deliver the stored event to the observer HTTP endpoint.
   - On success, the event is removed from the store.
   - On failure, the event is kept in the store and rescheduled for a later retry.
3. A background **retry job** periodically scans the store for events whose `nextRetryAt` has passed and attempts delivery again. Failed attempts are rescheduled using **exponential backoff**: the wait time doubles after each failure, starting from `edc.mds.observer.retry.interval`, and is capped at 1 hour.

This means no event is silently dropped due to a transient network error or observer downtime — it will keep being retried until it succeeds.

---

## Startup Sequence

The following diagram shows what happens when the participant connector starts with the observer properties configured:

```
Participant                         Observer
    |                                   |
    |-- Fetch catalog (DSP) ----------->|
    |<-- Dataset offer with policy -----|
    |                                   |
    |-- Initiate contract negotiation -->|
    |<-- ContractNegotiationFinalized --|
    |                                   |
    |-- Initiate transfer process ------>|
    |<-- TransferProcessStarted --------|
    |   (data address stored in vault)   |
    |                                   |
    |  [events now dispatched via HTTP]  |
```

If a FINALIZED negotiation with the observer already exists in the database (e.g. after a connector restart), the negotiation phase is skipped and the transfer is re-initiated directly on top of the existing agreement.
