# Transfer Process

The transfer process manages the actual data transfer between provider and consumer.

## Initiate Transfer Process

### PULL Flow

```http
POST /v4/transferprocesses
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TransferRequest",
  "protocol": "dataspace-protocol-http:2025-1",
  "counterPartyAddress": "https://provider.dataspaces.think-it.io/api/dsp/2025-1",
  "contractId": "contract-id",
  "transferType": "HttpData-PULL"
}
```

### PUSH Flow

The data destination is described by the `dataplaneMetadata` properties.

```http
POST /v4/transferprocesses
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TransferRequest",
  "protocol": "dataspace-protocol-http:2025-1",
  "counterPartyAddress": "https://provider.dataspaces.think-it.io/api/dsp/2025-1",
  "contractId": "contract-id",
  "transferType": "HttpData-PUSH",
  "dataplaneMetadata": {
    "@type": "DataplaneMetadata",
    "properties": {
      "https://w3id.org/edc/v0.0.1/ns/type": "HttpData",
      "https://w3id.org/edc/v0.0.1/ns/baseUrl": "https://example.com"
    }
  }
}
```

### S3 PUSH Flow

```http
POST /v4/transferprocesses
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TransferRequest",
  "protocol": "dataspace-protocol-http:2025-1",
  "counterPartyAddress": "https://provider.dataspaces.think-it.io/api/dsp/2025-1",
  "contractId": "contract-id",
  "transferType": "AmazonS3-PUSH",
  "dataplaneMetadata": {
    "@type": "DataplaneMetadata",
    "properties": {
      "https://w3id.org/edc/v0.0.1/ns/type": "AmazonS3",
      "https://w3id.org/edc/v0.0.1/ns/region": "us-east-1",
      "https://w3id.org/edc/v0.0.1/ns/bucketName": "my-bucket",
      "https://w3id.org/edc/v0.0.1/ns/objectName": "my-file.json",
      "https://w3id.org/edc/v0.0.1/ns/accessKeyId": "AKIA...",
      "https://w3id.org/edc/v0.0.1/ns/secretAccessKey": "secret..."
    }
  }
}
```

### Azure Blob PUSH Flow

```http
POST /v4/transferprocesses
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TransferRequest",
  "protocol": "dataspace-protocol-http:2025-1",
  "counterPartyAddress": "https://provider.dataspaces.think-it.io/api/dsp/2025-1",
  "contractId": "contract-id",
  "transferType": "AzureStorage-PUSH",
  "dataplaneMetadata": {
    "@type": "DataplaneMetadata",
    "properties": {
      "https://w3id.org/edc/v0.0.1/ns/type": "AzureStorage",
      "https://w3id.org/edc/v0.0.1/ns/account": "myaccount",
      "https://w3id.org/edc/v0.0.1/ns/container": "mycontainer",
      "https://w3id.org/edc/v0.0.1/ns/blobName": "my-file.json",
      "https://w3id.org/edc/v0.0.1/ns/secret": "{\"edctype\":\"dataspaceconnector:azuretoken\",\"sas\":\"sv=...&sig=...\",\"expiration\":1234567890}"
    }
  }
}
```

### Kafka PULL Flow

```http
POST /v4/transferprocesses
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TransferRequest",
  "protocol": "dataspace-protocol-http:2025-1",
  "counterPartyAddress": "https://provider.dataspaces.think-it.io/api/dsp/2025-1",
  "contractId": "contract-id",
  "transferType": "Kafka-PULL"
}
```

## Suspend Transfer Process

```http
POST /v4/transferprocesses/{id}/suspend
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "SuspendTransfer",
  "reason": "Suspension reason"
}
```

## Resume Transfer Process

```http
POST /v4/transferprocesses/{id}/resume
```

## Terminate Transfer Process

```http
POST /v4/transferprocesses/{id}/terminate
Content-Type: application/json

{
  "@context": "https://w3id.org/mobility-dataspace/connector/management/v1",
  "@type": "TerminateTransfer",
  "reason": "Termination reason"
}
```
