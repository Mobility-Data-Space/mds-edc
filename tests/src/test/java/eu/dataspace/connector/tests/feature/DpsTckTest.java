package eu.dataspace.connector.tests.feature;

import com.github.tomakehurst.wiremock.WireMockServer;
import eu.dataspace.connector.tests.Crypto;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.SignalingControlPlane;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.TckTest;
import org.eclipse.dataspacetck.core.system.ConsoleMonitor;
import org.eclipse.dataspacetck.dps.system.DpsSystemLauncher;
import org.eclipse.dataspacetck.runtime.TckRuntime;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static eu.dataspace.connector.tests.feature.DpsTckDataPlaneExtension.ASYNC;
import static eu.dataspace.connector.tests.feature.DpsTckDataPlaneExtension.DISCARD_SINK;
import static eu.dataspace.connector.tests.feature.DpsTckDataPlaneExtension.HOLD_SINK;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.eclipse.edc.util.io.Ports.getFreePort;
import static org.eclipse.dataspacetck.runtime.filter.DisplayNameFilter.includeName;
import static org.junit.platform.launcher.TagFilter.excludeTags;

/**
 * Runs the DPS TCK data plane verification against the standalone data plane ({@code data-plane-standalone} launcher):
 * the TCK acts as the control plane, it gets registered on the data plane and it calls the Data Plane Signaling API
 * with a token issued for it by the signaling authorization server.
 * <p>
 * The {@link DpsTckDataPlaneExtension} provides the push destinations the TCK cannot provide and makes the data plane
 * answer asynchronously when a test requires it. The HTTP profile tests are skipped: the data plane supports the EDC
 * transfer types (e.g. {@code HttpData-PULL}), not the DPS HTTP profiles, and so is
 * {@value #CONSUMER_PULL_COMPLETION}, as the data plane does not pull the data on the consumer side.
 */
@TckTest
public class DpsTckTest {

    private static final String DATA_PLANE = "dataplane";
    private static final int CALLBACK_PORT = getFreePort();
    private static final TckControlPlane CONTROL_PLANE = new TckControlPlane(URI.create("http://localhost:" + CALLBACK_PORT));
    private static final WireMockServer DATA_SOURCE = new WireMockServer(getFreePort());
    /**
     * Expects the consumer data plane to pull the data and to notify the completion: the MDS one does not pull, the
     * client does with the data address it gets.
     */
    private static final String CONSUMER_PULL_COMPLETION = "DP_C_PULL:03-01";

    @RegisterExtension
    @Order(0)
    static final VaultExtension VAULT = new VaultExtension();

    @RegisterExtension
    @Order(0)
    static final PostgresqlExtension POSTGRES = new PostgresqlExtension(DATA_PLANE);

    @RegisterExtension
    @Order(1)
    static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

    @RegisterExtension
    @Order(2)
    static final MdsDataPlane DATA_PLANE_RUNTIME = new MdsDataPlane(DATA_PLANE, CONTROL_PLANE, VAULT, POSTGRES, AUTHORIZATION_SERVER) {

        @Override
        public void boot(eu.dataspace.connector.tests.runtime.RuntimeType type) {
            // the transfer proxy keys, that a control plane would share with the data plane through the vault
            var keyPair = Crypto.generateKeyPair();
            VAULT.storeSecret(CONTROL_PLANE.getName(), "private-key-alias", Crypto.encode(keyPair.getPrivate()));
            VAULT.storeSecret(CONTROL_PLANE.getName(), "public-key-alias", Crypto.encode(keyPair.getPublic()));
            super.boot(type);
        }

        @Override
        public List<ServiceExtension> additionalExtensions() {
            return List.of(new DpsTckDataPlaneExtension());
        }
    };

    @BeforeAll
    static void startDataSource() {
        DATA_SOURCE.start();
        // the delay keeps the transfer running until the TCK waits for the completed callback
        DATA_SOURCE.stubFor(get(urlPathEqualTo("/data")).willReturn(ok("data").withFixedDelay(2000)));
    }

    @AfterAll
    static void stopDataSource() {
        DATA_SOURCE.stop();
    }

    @Timeout(300)
    @Test
    void dataPlane() {
        var properties = new HashMap<String, String>();
        properties.put("dataspacetck.debug", "true");
        properties.put("dataspacetck.callback.address", CONTROL_PLANE.getSignalingEndpoint().toString());
        properties.put("dataspacetck.port", String.valueOf(CALLBACK_PORT));
        properties.put("dataspacetck.dps.dataplane.url", DATA_PLANE_RUNTIME.getSignalingEndpoint().toString().replaceFirst("/dataflows$", ""));
        properties.put("dataspacetck.dps.dataplane.authorization", "Bearer " + controlPlaneToken());
        properties.putAll(providerPull());
        properties.putAll(consumerPull());
        properties.putAll(providerPush());
        properties.putAll(consumerPush());

        var result = TckRuntime.Builder.newInstance()
                .launcher(DpsSystemLauncher.class)
                .properties(properties)
                .addPackage("org.eclipse.dataspacetck.dps.verification.dataplane")
                .filters(excludeTags("http-profile"), includeName(name -> !name.startsWith(CONSUMER_PULL_COMPLETION)))
                .monitor(new ConsoleMonitor(true, true))
                .build()
                .execute();

        assertThat(result.getFailures()).isEmpty();
    }

    /**
     * The source is an HttpData address, passed as the asset {@code dataplaneMetadata} would be. The TCK default
     * profiles ("http-pull", "http-push") are not EDC transfer types: every test gets the HttpData ones.
     */
    private Map<String, String> providerPull() {
        var properties = new HashMap<String, String>();
        for (var test : new String[]{ "01_01", "01_02", "02_01", "02_02", "04_01", "05_01" }) {
            properties.put("DP_P_PULL_%s_PROFILE".formatted(test), "HttpData-PULL");
            properties.put("DP_P_PULL_%s_METADATA".formatted(test), source(test.equals("04_01")));
        }
        return properties;
    }

    /**
     * The consumer pull flows need no metadata: the data is pulled by the client with the data address the provider
     * sends, an asynchronous flow needs a destination to provision.
     */
    private Map<String, String> consumerPull() {
        var properties = new HashMap<String, String>();
        for (var test : new String[]{ "01_01", "01_02", "02_01", "02_02", "03_01", "04_01", "05_01" }) {
            properties.put("DP_C_PULL_%s_PROFILE".formatted(test), "HttpData-PULL");
        }
        properties.put("DP_C_PULL_04_01_METADATA", destination(true));
        return properties;
    }

    /**
     * The destination is the TCK callback endpoint, that receives no data: the flows push to the test sinks, the one
     * that completes the transfer for the test that waits for its completion, the one that keeps it running otherwise.
     */
    private Map<String, String> providerPush() {
        var properties = new HashMap<String, String>();
        for (var test : new String[]{ "01_01", "01_02", "02_01", "02_02", "03_01", "04_01" }) {
            var sink = test.equals("03_01") ? DISCARD_SINK : HOLD_SINK;
            properties.put("DP_P_PUSH_%s_PROFILE".formatted(test), sink + "-PUSH");
            properties.put("DP_P_PUSH_%s_ENDPOINTTYPE".formatted(test), sink);
            properties.put("DP_P_PUSH_%s_METADATA".formatted(test), source(test.equals("04_01")));
        }
        return properties;
    }

    /**
     * The destination is an HttpData address, passed as the transfer {@code dataplaneMetadata} would be.
     */
    private Map<String, String> consumerPush() {
        var properties = new HashMap<String, String>();
        for (var test : new String[]{ "01_01", "01_02", "02_01", "02_02", "03_01", "04_01" }) {
            properties.put("DP_C_PUSH_%s_PROFILE".formatted(test), "HttpData-PUSH");
            properties.put("DP_C_PUSH_%s_METADATA".formatted(test), destination(test.equals("04_01")));
        }
        return properties;
    }

    private String source(boolean async) {
        return httpDataAddress(DATA_SOURCE.baseUrl() + "/data", async);
    }

    private String destination(boolean async) {
        return httpDataAddress("http://localhost:%d/destination".formatted(getFreePort()), async);
    }

    /**
     * An HttpData address, as a JSON object: with {@code async} the data plane provisions a resource for the flow, so
     * it answers asynchronously.
     */
    private String httpDataAddress(String baseUrl, boolean async) {
        var properties = new HashMap<String, String>();
        properties.put(EDC_NAMESPACE + "type", "HttpData");
        properties.put(EDC_NAMESPACE + "baseUrl", baseUrl);
        if (async) {
            properties.put(ASYNC, "true");
        }
        return properties.entrySet().stream()
                .map(entry -> "\"%s\": \"%s\"".formatted(entry.getKey(), entry.getValue()))
                .collect(Collectors.joining(", ", "{", "}"));
    }

    /**
     * A token the TCK presents as the registered control plane, issued with the data plane as audience.
     */
    private String controlPlaneToken() {
        var clientId = CONTROL_PLANE.getParticipantContextId();
        var secret = AUTHORIZATION_SERVER.registerClient(clientId, DATA_PLANE);
        return given()
                .formParam("grant_type", "client_credentials")
                .formParam("client_id", clientId)
                .formParam("client_secret", secret)
                .post(AUTHORIZATION_SERVER.tokenUrl())
                .then()
                .statusCode(200)
                .extract().jsonPath().getString("access_token");
    }

    /**
     * The TCK, as the control plane the data plane is registered with: the data plane calls it back on its callback
     * endpoint.
     */
    private record TckControlPlane(URI callbackAddress) implements SignalingControlPlane {

        @Override
        public String getName() {
            return "tck";
        }

        @Override
        public String getId() {
            return "tck-participant";
        }

        @Override
        public String getParticipantContextId() {
            return "tck-control-plane";
        }

        @Override
        public URI getSignalingEndpoint() {
            return callbackAddress;
        }

        @Override
        public void registerDataPlane(Map<String, Object> registration) {
            // the TCK needs no registration, it is configured with the data plane endpoint
        }
    }
}
