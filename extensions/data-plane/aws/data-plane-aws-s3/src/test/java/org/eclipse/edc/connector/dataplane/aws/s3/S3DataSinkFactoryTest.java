/*
 *  Copyright (c) 2022 Bayerische Motoren Werke Aktiengesellschaft (BMW AG)
 *
 *  This program and the accompanying materials are made available under the
 *  terms of the Apache License, Version 2.0 which is available at
 *  https://www.apache.org/licenses/LICENSE-2.0
 *
 *  SPDX-License-Identifier: Apache-2.0
 *
 *  Contributors:
 *       Bayerische Motoren Werke Aktiengesellschaft (BMW AG)
 *       ZF Friedrichshafen AG
 *       Cofinity-X - additional test for secret deserialization
 *
 */

package org.eclipse.edc.connector.dataplane.aws.s3;

import org.eclipse.edc.aws.s3.AwsClientProvider;
import org.eclipse.edc.aws.s3.AwsSecretToken;
import org.eclipse.edc.aws.s3.AwsTemporarySecretToken;
import org.eclipse.edc.aws.s3.S3ClientRequest;
import org.eclipse.edc.aws.s3.spi.S3BucketSchema;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.controlplane.DataAddress;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class S3DataSinkFactoryTest {

    private static final String EDC_DATA_ADDRESS_SECRET = "https://w3id.org/edc/v0.0.1/ns/secret";

    private final AwsClientProvider clientProvider = mock();
    private final TypeManager typeManager = new JacksonTypeManager();

    private final S3DataSinkFactory factory = new S3DataSinkFactory(clientProvider, mock(), mock(), typeManager.getMapper(), 1024);

    @Test
    void validate_shouldSucceed_whenValidatorSucceeds() {
        var destination = TestFunctions.s3DataAddressWithCredentials();
        var request = createRequest(destination);

        var result = factory.validateRequest(request);

        assertThat(result).isSucceeded();
    }

    @Test
    void validate_shouldFail_whenValidatorFails() {
        // invalid S3 address (missing bucket/region) -> S3DestinationDataAddressValidator fails
        var destination = DataAddress.Builder.newInstance().type(S3BucketSchema.TYPE).build();
        var request = createRequest(destination);

        var result = factory.validateRequest(request);

        assertThat(result).isFailed();
    }
    
    @Test
    void createSink_shouldGetTheSecretTokenFromTheDataAddress() {
        var secretToken = new AwsSecretToken("accessKeyId", "secretAccessKey");
        var destination = TestFunctions.s3DataAddressWithCredentials().toBuilder()
                .property(EDC_DATA_ADDRESS_SECRET, typeManager.writeValueAsString(secretToken))
                .build();
        var request = createRequest(destination);

        var sink = factory.createSink(request);

        assertThat(sink).isNotNull().isInstanceOf(S3DataSink.class);
        var captor = ArgumentCaptor.forClass(S3ClientRequest.class);
        verify(clientProvider).s3Client(captor.capture());
        var s3ClientRequest = captor.getValue();
        assertThat(s3ClientRequest.region()).isEqualTo(TestFunctions.VALID_REGION);
        assertThat(s3ClientRequest.secretToken()).isEqualTo(secretToken);
        assertThat(s3ClientRequest.endpointOverride()).isNull();
    }

    @Test
    void createSink_shouldGetTheTemporarySecretTokenFromTheDataAddress() {
        var temporaryKey = new AwsTemporarySecretToken("temporaryId", "temporarySecret", "temporaryToken", 10);
        var destination = TestFunctions.s3DataAddressWithCredentials().toBuilder()
                .property(EDC_DATA_ADDRESS_SECRET, typeManager.writeValueAsString(temporaryKey))
                .build();
        var request = createRequest(destination);

        var sink = factory.createSink(request);

        assertThat(sink).isNotNull().isInstanceOf(S3DataSink.class);
        var captor = ArgumentCaptor.forClass(S3ClientRequest.class);
        verify(clientProvider).s3Client(captor.capture());
        var s3ClientRequest = captor.getValue();
        assertThat(s3ClientRequest.region()).isEqualTo(TestFunctions.VALID_REGION);
        assertThat(s3ClientRequest.secretToken()).isInstanceOf(AwsTemporarySecretToken.class);
        assertThat(s3ClientRequest.endpointOverride()).isNull();
    }

    @Test
    void createSink_shouldCreateDataSinkWithCredentialsInDataAddressIfTheresNoSecret() {
        var destination = TestFunctions.s3DataAddressWithCredentials();
        var request = createRequest(destination);

        var sink = factory.createSink(request);

        assertThat(sink).isNotNull().isInstanceOf(S3DataSink.class);
        var captor = ArgumentCaptor.forClass(S3ClientRequest.class);
        verify(clientProvider).s3Client(captor.capture());
        var s3ClientRequest = captor.getValue();
        assertThat(s3ClientRequest.region()).isEqualTo(TestFunctions.VALID_REGION);
        assertThat(s3ClientRequest.secretToken()).isEqualTo(new AwsSecretToken(TestFunctions.VALID_ACCESS_KEY_ID, TestFunctions.VALID_SECRET_ACCESS_KEY));
        assertThat(s3ClientRequest.endpointOverride()).isNull();
    }

    @Test
    void validate_shouldFail_whenNoCredentials() {
        var request = createRequest(TestFunctions.s3DataAddressWithoutCredentials());

        var result = factory.validateRequest(request);

        assertThat(result).isFailed();
    }

    @Test
    void createSink_shouldNotFallBackToDefaultCredentials() {
        var request = createRequest(TestFunctions.s3DataAddressWithoutCredentials());

        assertThatThrownBy(() -> factory.createSink(request))
                .isInstanceOf(EdcException.class)
                .hasMessageContaining("must contain credentials");
        verifyNoInteractions(clientProvider);
    }

    @Test
    void createSink_shouldNotResolveKeyNameFromTheVault() {
        var destination = TestFunctions.s3DataAddressWithoutCredentials().toBuilder()
                .property("keyName", "any-local-secret")
                .build();
        var request = createRequest(destination);

        assertThatThrownBy(() -> factory.createSink(request)).isInstanceOf(EdcException.class);
        verifyNoInteractions(clientProvider);
    }

    @Test
    void createSink_shouldThrowExceptionIfValidationFails() {
        var destination = DataAddress.Builder.newInstance()
                .type(S3BucketSchema.TYPE)
                .build();

        var request = createRequest(destination);

        assertThatThrownBy(() -> factory.createSink(request)).isInstanceOf(EdcException.class);
    }

    private DataFlowStartMessage createRequest(DataAddress destination) {
        return DataFlowStartMessage.Builder.newInstance()
                .id(UUID.randomUUID().toString())
                .processId(UUID.randomUUID().toString())
                .sourceDataAddress(DataAddress.Builder.newInstance().type(S3BucketSchema.TYPE).build())
                .destinationDataAddress(destination)
                .build();
    }

}
