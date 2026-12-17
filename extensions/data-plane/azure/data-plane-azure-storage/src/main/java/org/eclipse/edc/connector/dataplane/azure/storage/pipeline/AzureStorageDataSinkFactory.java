/*
 *  Copyright (c) 2022 Microsoft Corporation
 *
 *  This program and the accompanying materials are made available under the
 *  terms of the Apache License, Version 2.0 which is available at
 *  https://www.apache.org/licenses/LICENSE-2.0
 *
 *  SPDX-License-Identifier: Apache-2.0
 *
 *  Contributors:
 *       Microsoft Corporation - initial API and implementation
 *
 */

package org.eclipse.edc.connector.dataplane.azure.storage.pipeline;

import org.eclipse.edc.azure.blob.AzureBlobStoreSchema;
import org.eclipse.edc.azure.blob.AzureSasToken;
import org.eclipse.edc.azure.blob.api.BlobStoreApi;
import org.eclipse.edc.connector.dataplane.azure.storage.DestinationBlobName;
import org.eclipse.edc.connector.dataplane.azure.storage.metadata.BlobMetadataProvider;
import org.eclipse.edc.connector.dataplane.spi.pipeline.DataSink;
import org.eclipse.edc.connector.dataplane.spi.pipeline.DataSinkFactory;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.ExecutorService;

import static org.eclipse.edc.azure.blob.AzureBlobStoreSchema.ACCOUNT_NAME;
import static org.eclipse.edc.azure.blob.AzureBlobStoreSchema.BLOB_NAME;
import static org.eclipse.edc.azure.blob.AzureBlobStoreSchema.BLOB_PREFIX;
import static org.eclipse.edc.azure.blob.AzureBlobStoreSchema.CONTAINER_NAME;
import static org.eclipse.edc.azure.blob.validator.AzureStorageValidator.validateAccountName;
import static org.eclipse.edc.azure.blob.validator.AzureStorageValidator.validateContainerName;

/**
 * Instantiates {@link AzureStorageDataSink}s for requests whose source data type is {@link AzureBlobStoreSchema#TYPE}.
 */
public class AzureStorageDataSinkFactory implements DataSinkFactory {
    // Was DataAddress.EDC_DATA_ADDRESS_SECRET, removed in EDC 1.0.0; preserves the pre-1.0 inline-secret property key.
    private static final String EDC_DATA_ADDRESS_SECRET = "https://w3id.org/edc/v0.0.1/ns/secret";
    private final BlobStoreApi blobStoreApi;
    private final ExecutorService executorService;
    private final int partitionSize;
    private final Monitor monitor;
    private final TypeManager typeManager;
    private final BlobMetadataProvider metadataProvider;

    public AzureStorageDataSinkFactory(BlobStoreApi blobStoreApi, ExecutorService executorService, int partitionSize, Monitor monitor,
                                       TypeManager typeManager, BlobMetadataProvider metadataProvider) {
        this.blobStoreApi = blobStoreApi;
        this.executorService = executorService;
        this.partitionSize = partitionSize;
        this.monitor = monitor;
        this.typeManager = typeManager;
        this.metadataProvider = metadataProvider;
    }

    @Override
    public String supportedType() {
        return AzureBlobStoreSchema.TYPE;
    }

    @Override
    public DataSink createSink(DataFlowStartMessage request) {
        var validate = validateRequest(request);
        if (validate.failed()) {
            throw new EdcException(validate.getFailure().getMessages().toString());
        }

        var dataAddress = request.getDestinationDataAddress();
        var secret = dataAddress.getStringProperty(EDC_DATA_ADDRESS_SECRET);
        var token = typeManager.readValue(secret, AzureSasToken.class);
        var folderName = dataAddress.getStringProperty(AzureBlobStoreSchema.FOLDER_NAME);
        var blobName = dataAddress.getStringProperty(AzureBlobStoreSchema.BLOB_NAME);
        var destinationBlobName = new DestinationBlobName(blobName, folderName);

        return AzureStorageDataSink.Builder.newInstance()
                .accountName(dataAddress.getStringProperty(ACCOUNT_NAME))
                .containerName(dataAddress.getStringProperty(AzureBlobStoreSchema.CONTAINER_NAME))
                .destinationBlobName(destinationBlobName)
                .sharedAccessSignature(token.getSas())
                .requestId(request.getId())
                .partitionSize(partitionSize)
                .blobStoreApi(blobStoreApi)
                .executorService(executorService)
                .monitor(monitor)
                .request(request)
                .metadataProvider(metadataProvider)
                .build();
    }

    @Override
    public @NotNull Result<Void> validateRequest(DataFlowStartMessage request) {
        var dataAddress = request.getDestinationDataAddress();
        var dataSourceAddress = request.getSourceDataAddress();

        try {
            validateAccountName(dataAddress.getStringProperty(ACCOUNT_NAME));
            validateContainerName(dataAddress.getStringProperty(CONTAINER_NAME));
            if (dataAddress.getStringProperty(EDC_DATA_ADDRESS_SECRET) == null) {
                // the destination is provided by the counterparty: its SAS token must be inline, a keyName is never
                // resolved from the local vault, as that would let the counterparty pick any local secret.
                throw new IllegalArgumentException("SAS token not found in property '%s'".formatted(EDC_DATA_ADDRESS_SECRET));
            }
            if (dataSourceAddress.hasProperty(BLOB_PREFIX)) {
                if (dataSourceAddress.hasProperty(BLOB_NAME)) {
                    monitor.warning("Folder transfer (property '%s' is present), will ignore the blob name (property '%s')".formatted(BLOB_PREFIX, BLOB_NAME));
                }
            }
        } catch (IllegalArgumentException e) {
            return Result.failure("AzureStorage destination address is invalid: " + e.getMessage());
        }
        return Result.success();
    }
}
