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
import org.eclipse.edc.connector.dataplane.azure.storage.metadata.BlobMetadataProvider;
import org.eclipse.edc.connector.dataplane.azure.storage.metadata.BlobMetadataProviderImpl;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.eclipse.edc.azure.blob.testfixtures.AzureStorageTestFixtures.createAccountName;
import static org.eclipse.edc.azure.blob.testfixtures.AzureStorageTestFixtures.createBlobPrefix;
import static org.eclipse.edc.azure.blob.testfixtures.AzureStorageTestFixtures.createContainerName;
import static org.eclipse.edc.azure.blob.testfixtures.AzureStorageTestFixtures.createRequest;
import static org.mockito.Mockito.mock;

class AzureStorageDataSinkFactoryTest {
    private final BlobStoreApi blobStoreApi = mock();
    private final TypeManager typeManager = new JacksonTypeManager();
    private final Monitor monitor = mock();
    private final BlobMetadataProvider metadataProvider = new BlobMetadataProviderImpl(monitor);
    private final AzureStorageDataSinkFactory factory = new AzureStorageDataSinkFactory(blobStoreApi, Executors.newFixedThreadPool(1), 5, monitor, typeManager, metadataProvider);
    private final DataFlowStartMessage.Builder request = createRequest(AzureBlobStoreSchema.TYPE);
    private final DataFlowStartMessage.Builder invalidRequest = createRequest("test-type");
    private final DataAddress.Builder dataAddress = DataAddress.Builder.newInstance().type(AzureBlobStoreSchema.TYPE);

    private final String accountName = createAccountName();
    private final String containerName = createContainerName();

    private final String blobPrefix = createBlobPrefix();
    private static final String SECRET = "https://w3id.org/edc/v0.0.1/ns/secret";
    private final AzureSasToken token = new AzureSasToken("test-writeonly-sas", new Random().nextLong());

    @Test
    void validate_whenRequestValid_succeeds() {
        assertThat(factory.validateRequest(request.destinationDataAddress(dataAddress
                                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                                .property(SECRET, typeManager.writeValueAsString(token))
                                .build())
                        .build())
                .succeeded()).isTrue();
    }

    @Test
    void validate_whenFolderRequestValid_succeeds() {
        assertThat(factory.validateRequest(request.destinationDataAddress(dataAddress
                                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                                .property(SECRET, typeManager.writeValueAsString(token))
                                .build())
                        .sourceDataAddress(dataAddress.property(AzureBlobStoreSchema.BLOB_PREFIX, blobPrefix).build())
                        .build())
                .succeeded()).isTrue();
    }

    @Test
    void validate_whenMissingAccountName_fails() {
        assertThat(factory.validateRequest(request.destinationDataAddress(dataAddress
                                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                                .property(SECRET, typeManager.writeValueAsString(token))
                                .build())
                        .build())
                .failed()).isTrue();
    }

    @Test
    void validate_whenMissingContainerName_fails() {
        assertThat(factory.validateRequest(request.destinationDataAddress(dataAddress
                                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                                .property(SECRET, typeManager.writeValueAsString(token))
                                .build())
                        .build())
                .failed()).isTrue();
    }

    @Test
    void validate_whenMissingSecret_fails() {
        assertThat(factory.validateRequest(request.destinationDataAddress(dataAddress
                                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                                .build())
                        .build())
                .failed()).isTrue();
    }

    @Test
    void createSink_whenValidRequest_succeeds() {
        var validRequest = request.destinationDataAddress(dataAddress
                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                .property(SECRET, typeManager.writeValueAsString(token))
                .build());
        assertThat(factory.createSink(validRequest.build())).isNotNull();
    }

    @Test
    void createSink_whenInvalidRequest_fails() {
        assertThatThrownBy(() -> factory.createSink(invalidRequest.build()))
                .isInstanceOf(EdcException.class)
                .hasMessageContaining("AzureStorage destination address is invalid: Invalid account name, the name may not be null, empty or blank");
    }

    @Test
    void createSink_whenOnlyKeyNameIsProvided_failsWithoutResolvingIt() {
        var validRequest = request.destinationDataAddress(dataAddress
                .property(AzureBlobStoreSchema.ACCOUNT_NAME, accountName)
                .property(AzureBlobStoreSchema.CONTAINER_NAME, containerName)
                .property("keyName", "any-local-secret")
                .build());
        assertThatThrownBy(() -> factory.createSink(validRequest.build()))
                .isInstanceOf(EdcException.class)
                .hasMessageContaining("SAS token not found");
    }
}
