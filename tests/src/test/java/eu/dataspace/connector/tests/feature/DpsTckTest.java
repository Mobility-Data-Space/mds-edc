package eu.dataspace.connector.tests.feature;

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
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.util.io.Ports.getFreePort;
import static org.junit.platform.launcher.TagFilter.excludeTags;

/**
 * Runs the DPS TCK data plane verification against the standalone data plane ({@code data-plane-standalone} launcher):
 * the TCK acts as the control plane, it gets registered on the data plane and it calls the Data Plane Signaling API
 * with a token issued for it by the signaling authorization server.
 */
@TckTest
public class DpsTckTest {

    private static final String DATA_PLANE = "dataplane";
    private static final int CALLBACK_PORT = getFreePort();
    private static final TckControlPlane CONTROL_PLANE = new TckControlPlane(URI.create("http://localhost:" + CALLBACK_PORT));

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
    };

    @Timeout(300)
    @Test
    void dataPlane() {
        var properties = new HashMap<String, String>();
        properties.put("dataspacetck.debug", "true");
        properties.put("dataspacetck.callback.address", CONTROL_PLANE.getSignalingEndpoint().toString());
        properties.put("dataspacetck.port", String.valueOf(CALLBACK_PORT));
        properties.put("dataspacetck.dps.dataplane.url", DATA_PLANE_RUNTIME.getSignalingEndpoint().toString().replaceFirst("/dataflows$", ""));
        properties.put("dataspacetck.dps.dataplane.authorization", "Bearer " + controlPlaneToken());
        properties.putAll(profiles());

        var result = TckRuntime.Builder.newInstance()
                .launcher(DpsSystemLauncher.class)
                .properties(properties)
                .addPackage("org.eclipse.dataspacetck.dps.verification.dataplane")
                .filters(excludeTags("http-profile"))
                .monitor(new ConsoleMonitor(true, true))
                .build()
                .execute();

        assertThat(result.getFailures()).isEmpty();
    }

    /**
     * The TCK default profiles ("http-pull", "http-push") are not EDC transfer types: map every test onto the HttpData
     * ones.
     */
    private Map<String, String> profiles() {
        var profiles = new HashMap<String, String>();
        for (var test : new String[]{ "01_01", "01_02", "02_01", "02_02", "03_01", "04_01" }) {
            profiles.put("DP_P_PULL_%s_PROFILE".formatted(test), "HttpData-PULL");
            profiles.put("DP_C_PULL_%s_PROFILE".formatted(test), "HttpData-PULL");
            profiles.put("DP_P_PUSH_%s_PROFILE".formatted(test), "HttpData-PUSH");
            profiles.put("DP_C_PUSH_%s_PROFILE".formatted(test), "HttpData-PUSH");
        }
        return profiles;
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
