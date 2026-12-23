/*
 * Copyright (c) 2026 Mobility Data Space
 *
 * This program and the accompanying materials are made available under the
 * terms of the Apache License, Version 2.0 which is available at
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Contributors:
 *      Think-it GmbH - initial API and implementation
 */

package eu.dataspace.connector.tests.extensions;

import eu.dataspace.connector.tests.DockerImages;
import io.restassured.http.ContentType;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static eu.dataspace.connector.tests.Crypto.generateEcKey;
import static io.restassured.RestAssured.given;
import static java.util.Collections.emptyMap;
import static java.util.Map.entry;
import static org.eclipse.edc.util.io.Ports.getFreePort;

public class IssuerExtension implements BeforeAllCallback, AfterAllCallback {

    /**
     * The MDS credentials context: it maps the credential types to their MDS IRIs, so that the MDS policy constraints
     * recognize them.
     */
    public static final String MDS_CREDENTIALS_CONTEXT = "https://w3id.org/mobility-dataspace/2026/1/credentials/context.jsonld";
    private static final String SUPER_USER = "super-user";
    private static final String SUPER_USER_API_KEY = Base64.getEncoder().encodeToString(SUPER_USER.getBytes()) + "." + UUID.randomUUID();

    private final GenericContainer<?> container = new GenericContainer<>(DockerImages.fromDockerfile("issuer/Dockerfile"));

    private final LazySupplier<URI> didEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/"));
    private final LazySupplier<URI> issuanceEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/issuance"));
    private final LazySupplier<URI> issueradminEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/issueradmin"));
    private final LazySupplier<URI> identityEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/identity"));
    private final LazySupplier<String> did = new LazySupplier<>(() -> "did:web:localhost%%3A%d:issuer".formatted(didEndpoint.get().getPort()));
    private final String participantContextId = UUID.randomUUID().toString();
    private final PostgresqlExtension postgresExtension;
    private final VaultExtension vaultExtension;
    private String issuerParticipantApiKey;

    public IssuerExtension(PostgresqlExtension postgresExtension, VaultExtension vaultExtension) {
        this.postgresExtension = postgresExtension;
        this.vaultExtension = vaultExtension;
    }

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        container.withEnv(Map.ofEntries(
                entry("web.http.port", String.valueOf(getFreePort())),
                entry("web.http.path", "/api"),
                entry("web.http.version.port", String.valueOf(getFreePort())),
                entry("web.http.version.path", "/version"),
                entry("web.http.did.port", String.valueOf(didEndpoint.get().getPort())),
                entry("web.http.did.path", didEndpoint.get().getPath()),
                entry("web.http.identity.port", String.valueOf(identityEndpoint.get().getPort())),
                entry("web.http.identity.path", identityEndpoint.get().getPath()),
                entry("web.http.issuance.port", String.valueOf(issuanceEndpoint.get().getPort())),
                entry("web.http.issuance.path", issuanceEndpoint.get().getPath()),
                entry("web.http.issueradmin.port", String.valueOf(issueradminEndpoint.get().getPort())),
                entry("web.http.issueradmin.path", issueradminEndpoint.get().getPath()),
                entry("edc.identityhub.superuser.id", SUPER_USER),
                entry("edc.identityhub.superuser.api.key", SUPER_USER_API_KEY),
                entry("edc.iam.did.web.use.https", "false"),
                entry("edc.issuer.statuslist.signing.key.alias", "%s-privatekey-alias".formatted(did.get())),
                entry("edc.encryption.strict", "false"),
                // since EDC 1.0.0-RC9 vault and persistence implementations are selected by feature flags, defaulting to in-memory
                entry("edc.feature.vault", "hashicorp"),
                entry("edc.feature.persistence", "postgres"),
                entry("eu.dataspace.issuer.postgresql.migration.schema", "test_schema")
        ));
        container.withEnv(postgresExtension.getConfig("issuer").getEntries());
        container.withEnv(vaultExtension.getConfig("issuer").getEntries());
        container.withNetworkMode("host");
        container.withLogConsumer(o -> System.out.println("[issuer] " + o.getUtf8StringWithoutLineEnding()));
        container.waitingFor(Wait.forLogMessage(".*Runtime.*ready.*", 1));
        container.withCreateContainerCmdModifier(cmd -> cmd
                .withEntrypoint("/bin/sh")
                .withCmd("/app/bin/issuer", "--log-level=DEBUG"));
        container.start();

        registerIssuerParticipantContext();
    }

    @Override
    public void afterAll(ExtensionContext context) throws Exception {
        container.stop();
    }

    public LazySupplier<String> did() {
        return did;
    }

    public void registerHolder(String holderDid, String name) {
        registerHolder(holderDid, name, Map.of());
    }

    /**
     * Registers a holder that belongs to the MDS groups, the claim of its GroupMembershipCredential.
     *
     * @param groups the comma-separated groups
     */
    public void registerHolder(String holderDid, String name, String groups) {
        registerHolder(holderDid, name, Map.of("groups", groups));
    }

    private void registerHolder(String holderDid, String name, Map<String, Object> additionalProperties) {
        var properties = new HashMap<String, Object>(Map.of(
                "participantName", name,
                "membershipType", "standard member",
                "membershipStartDate", Instant.now().getEpochSecond()
        ));
        properties.putAll(additionalProperties);
        given()
                .baseUri(issueradminEndpoint.get().toString())
                .header("x-api-key", issuerParticipantApiKey)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "holderId", holderDid,
                        "did", holderDid,
                        "name", name,
                        "properties", properties
                ))
                .post("/v1/participants/{participantContextId}/holders", participantContextId)
                .then()
                .log().ifValidationFails()
                .statusCode(201);
    }

    /**
     * Registers the holder attestation and the MDS credential definitions: the MembershipCredential and the
     * GroupMembershipCredential, whose groups are the {@code groups} holder property.
     */
    public void registerAttestationAndCredentialDefinition() {
        given()
                .baseUri(issueradminEndpoint.get().toString())
                .header("x-api-key", issuerParticipantApiKey)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "id", "attestation-id",
                        "attestationType", "holder",
                        "configuration", emptyMap()
                ))
                .post("/v1/participants/{participantContextId}/attestations", participantContextId)
                .then()
                .log().ifValidationFails()
                .statusCode(201);

        given()
                .baseUri(issueradminEndpoint.get().toString())
                .header("x-api-key", issuerParticipantApiKey)
                .contentType(ContentType.JSON)
                .body(Map.ofEntries(
                        entry("id", "membershipCredential-id"),
                        entry("jsonSchema", "{}"),
                        entry("jsonSchemaUrl", "https://example.com/schema"),
                        entry("credentialType", "MembershipCredential"),
                        entry("attestations", List.of("attestation-id")),
                        entry("validity", Duration.ofDays(365).toSeconds()),
                        entry("mappings", List.of(
                                Map.ofEntries(
                                        entry("input", "participantName"),
                                        entry("output", "credentialSubject.name"),
                                        entry("required", "true")
                                )
                        )),
                        entry("additionalContext", List.of(MDS_CREDENTIALS_CONTEXT)),
                        entry("format", "VC2_0_JOSE")
                ))
                .post("/v1/participants/{participantContextId}/credentialdefinitions", participantContextId)
                .then()
                .log().ifValidationFails()
                .statusCode(201);

        given()
                .baseUri(issueradminEndpoint.get().toString())
                .header("x-api-key", issuerParticipantApiKey)
                .contentType(ContentType.JSON)
                .body(Map.ofEntries(
                        entry("id", "groupMembershipCredential-id"),
                        entry("jsonSchema", "{}"),
                        entry("jsonSchemaUrl", "https://example.com/schema"),
                        entry("credentialType", "GroupMembershipCredential"),
                        entry("attestations", List.of("attestation-id")),
                        entry("validity", Duration.ofDays(365).toSeconds()),
                        entry("mappings", List.of(
                                Map.ofEntries(
                                        entry("input", "groups"),
                                        entry("output", "credentialSubject.groups"),
                                        entry("required", "true")
                                )
                        )),
                        entry("additionalContext", List.of(MDS_CREDENTIALS_CONTEXT)),
                        entry("format", "VC2_0_JOSE")
                ))
                .post("/v1/participants/{participantContextId}/credentialdefinitions", participantContextId)
                .then()
                .log().ifValidationFails()
                .statusCode(201);
    }

    private void registerIssuerParticipantContext() {
        var participantKey = generateEcKey("%s#key1".formatted(did.get()));

        var privateKeyAlias = "%s-privatekey-alias".formatted(did.get());
        vaultExtension.storeSecret("issuer", privateKeyAlias, participantKey.toJSONString());

        issuerParticipantApiKey = given()
                .baseUri(identityEndpoint.get().toString())
                .header("x-api-key", SUPER_USER_API_KEY)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "participantContextId", participantContextId,
                        "did", did.get(),
                        "active", "true",
                        "serviceEndpoint", Map.of(
                                "id", UUID.randomUUID().toString(),
                                "type", "IssuerService",
                                "serviceEndpoint", "%s/v1/participants/%s".formatted(
                                        issuanceEndpoint.get().toString(),
                                        participantContextId
                                )
                        ),
                        "key", Map.of(
                                "keyId", participantKey.getKeyID(),
                                "privateKeyAlias", privateKeyAlias,
                                "publicKeyJwk", participantKey.toPublicJWK().toJSONObject()
                        )
                ))
                .post("/v1/participants")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract()
                .body().jsonPath().getString("apiKey");
    }

}
