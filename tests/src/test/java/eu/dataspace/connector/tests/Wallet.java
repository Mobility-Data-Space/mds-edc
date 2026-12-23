package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.runtime.EmbeddedTestRuntime;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.runtime.TestRuntime;
import org.eclipse.edc.identityhub.spi.credential.request.model.HolderCredentialRequest;
import org.eclipse.edc.identityhub.spi.credential.request.model.HolderRequestState;
import org.eclipse.edc.identityhub.spi.credential.request.store.HolderCredentialRequestStore;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.net.URI;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static java.util.Map.entry;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.util.io.Ports.getFreePort;
import static org.hamcrest.Matchers.is;

public class Wallet implements BeforeAllCallback, AfterAllCallback {

    private static final String SUPER_USER = "super-user";
    private static final String SUPER_USER_API_KEY = Base64.getEncoder().encodeToString(SUPER_USER.getBytes()) + "." + UUID.randomUUID();

    private final Function<RuntimeType, TestRuntime> runtimeFactory;
    private TestRuntime runtime;
    private final String[] participants;
    private final Map<String, WalletParticipantContext> participantContexts = new HashMap<>();
    private final LazySupplier<URI> stsEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/sts"));
    private final LazySupplier<URI> didEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/"));
    private final LazySupplier<URI> credentialsEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/credentials"));
    private final LazySupplier<URI> identityEndpoint = new LazySupplier<>(() -> URI.create("http://localhost:" + getFreePort() + "/identity"));

    /**
     * The runtime is created at boot, with the type declared on the test class, see {@link RuntimeType#of(ExtensionContext)}.
     */
    public Wallet(Function<RuntimeType, TestRuntime> runtimeFactory, String[] participants) {
        this.runtimeFactory = runtimeFactory;
        this.participants = participants;
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        runtime = runtimeFactory.apply(RuntimeType.of(context))
                .configurationProvider(this::configuration);

        runtime.boot();

        for (var participant : participants) {
            var did = didFor(participant);
            participantContexts.put(did.get(), registerParticipantContext(did));
        }
    }

    public Config configuration() {
        return ConfigFactory.fromMap(Map.ofEntries(
                entry("web.http.port", String.valueOf(getFreePort())),
                entry("web.http.path", "/api"),
                entry("web.http.credentials.port", String.valueOf(credentialsEndpoint.get().getPort())),
                entry("web.http.credentials.path", credentialsEndpoint.get().getPath()),
                entry("web.http.did.port", String.valueOf(didEndpoint.get().getPort())),
                entry("web.http.did.path", didEndpoint.get().getPath()),
                entry("web.http.identity.port", String.valueOf(identityEndpoint.get().getPort())),
                entry("web.http.identity.path", identityEndpoint.get().getPath()),
                entry("web.http.sts.port", String.valueOf(stsEndpoint.get().getPort())),
                entry("web.http.sts.path", stsEndpoint.get().getPath()),
                entry("edc.identityhub.superuser.id", SUPER_USER),
                entry("edc.identityhub.superuser.api.key", SUPER_USER_API_KEY),
                entry("edc.iam.did.web.use.https", "false")
        ));
    }

    @Override
    public void afterAll(ExtensionContext context) {
        runtime.shutdown();
    }

    public void requestCredentialIssuance(String participantDid, String issuerDid) {
        requestCredentialIssuance(participantDid, issuerDid, "membershipCredential-id", "MembershipCredential");
    }

    /**
     * Requests the MDS GroupMembershipCredential, for a holder registered with its groups.
     */
    public void requestGroupMembershipCredentialIssuance(String participantDid, String issuerDid) {
        requestCredentialIssuance(participantDid, issuerDid, "groupMembershipCredential-id", "GroupMembershipCredential");
    }

    private void requestCredentialIssuance(String participantDid, String issuerDid, String credentialDefinitionId, String credentialType) {
        // the holderPid must not be set in the request: IdentityHub assigns it and returns it in the Location header
        var requestCredentialIssuance = Map.of(
                "issuerDid", issuerDid,
                "credentials", List.of(Map.of(
                        "id", credentialDefinitionId,
                        "type", credentialType,
                        "format", "VC2_0_JOSE"
                ))
        );

        var participantContext = participantContexts.get(participantDid);

        var location = given()
                .baseUri(identityEndpoint.get().toString())
                .contentType(JSON)
                .header("x-api-key", participantContext.credentials().apiKey())
                .body(requestCredentialIssuance)
                .post("/v1/participants/%s/credentials/request".formatted(participantContext.participantContextId()))
                .then()
                .log().ifValidationFails()
                .statusCode(201)
                .extract().header("Location");

        var holderPid = location.substring(location.lastIndexOf('/') + 1);

        await().untilAsserted(() -> {
            var path = "/v1/participants/%s/credentials/request/%s"
                    .formatted(participantContext.participantContextId(), holderPid);

            given()
                    .baseUri(identityEndpoint.get().toString())
                    .header("x-api-key", participantContext.credentials().apiKey())
                    .get(path)
                    .then()
                    .statusCode(200)
                    .body("status", is("ISSUED"));
        });
    }

    public LazySupplier<String> didFor(String name) {
        return new LazySupplier<>(() -> "did:web:localhost%%3A%d:%s".formatted(didEndpoint.get().getPort(), name));
    }

    public String tokenEndpoint() {
        return stsEndpoint.get() + "/token";
    }

    public String createPendingCredentialRequest(String holderDid, String issuerDid) {
        var requestId = UUID.randomUUID().toString();
        EmbeddedTestRuntime.getService(runtime, HolderCredentialRequestStore.class).save(HolderCredentialRequest.Builder.newInstance()
                .issuerDid(issuerDid)
                .participantContextId(participantContexts.get(holderDid).participantContextId())
                .requestId(requestId)
                .state(HolderRequestState.REQUESTED.code())
                .requestedCredential("membershipCredential-id", "MembershipCredential", "VC2_0_JOSE")
                .requestedCredential("sensitiveDataCredential-id", "SensitiveDataCredential", "VC2_0_JOSE")
                .build()).orElseThrow(f -> new IllegalStateException(f.getFailureDetail()));
        return requestId;
    }

    public WalletParticipantContextCredentials clientCredentials(String did) {
        return participantContexts.get(did).credentials();
    }

    private WalletParticipantContext registerParticipantContext(LazySupplier<String> did) {
        var participantContextId = UUID.randomUUID().toString();

        var credentials = given()
                .baseUri(identityEndpoint.get().toString())
                .header("x-api-key", SUPER_USER_API_KEY)
                .contentType(JSON)
                .body(Map.of(
                        "participantContextId", participantContextId,
                        "did", did.get(),
                        "active", "true",
                        "serviceEndpoint", Map.of(
                                "id", "%s#credential-service".formatted(did.get()),
                                "type", "CredentialService",
                                "serviceEndpoint", "%s/v1/participants/%s".formatted(
                                        credentialsEndpoint.get().toString(),
                                        participantContextId
                                )
                        ),
                        "key", Map.of(
                                "keyId", "%s#key1".formatted(did.get()),
                                "privateKeyAlias", "%s-privatekey-alias".formatted(did.get()),
                                "keyGeneratorParams", Map.of(
                                        "algorithm", "EC"
                                )
                        )
                ))
                .post("/v1/participants")
                .then()
                .log().ifValidationFails()
                .statusCode(200)
                .extract()
                .body().as(WalletParticipantContextCredentials.class);

        return new WalletParticipantContext(participantContextId, credentials);
    }

}
