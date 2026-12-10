package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.Crypto;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.runtime.DockerTestRuntime;
import eu.dataspace.connector.tests.tags.DockerTest;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Map.entry;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * Boots the published Docker images with the configuration of the embedded tests, and verifies that they bundle the
 * extensions whose absence would go unnoticed, because EDC would silently fall back to a default provider
 * (e.g. InMemoryVault, in-memory stores).
 */
@DockerTest
class DockerImagesTest {

    private static final Pattern INITIALIZED = Pattern.compile("^DEBUG \\S+ Initialized (.+)$");

    private static final List<String> VAULT_EXTENSIONS = List.of(
            // libs.edc.vault.hashicorp
            "Hashicorp Vault"
    );
    private static final List<String> STORE_EXTENSIONS = List.of(
            // libs.edc.controlplane.feature.sql.bom
            "org.eclipse.edc.connector.controlplane.store.sql.assetindex.SqlAssetIndexServiceExtension",
            // :extensions:data-plane:sql
            "Sql Data Plane Store",
            "SQL Data Source Store",
            "Sql AccessTokenData Store",
            "SQL Observer Event Store"
    );
    private static final List<String> DATA_PLANE_STORE_EXTENSIONS = List.of(
            // :extensions:data-plane:sql
            "Sql Data Plane Store",
            "Sql AccessTokenData Store"
    );
    private static final List<String> WALLET_EXTENSIONS = List.of(
            // libs.edc.identityhub.feature.sql.bom
            "org.eclipse.edc.identityhub.store.sql.credentials.SqlCredentialStoreExtension"
    );

    @Nested
    class InMemory {

        private static final MdsParticipant CONNECTOR = participant("connector");

        @Test
        void shouldBoot() {
            var runtime = launcher("connector-inmemory", CONNECTOR.getConfiguration());
            try {
                assertThatNoException().isThrownBy(runtime::boot);
            } finally {
                runtime.shutdown();
            }
        }

        @Test
        void shouldBootDcp() {
            var runtime = launcher("connector-inmemory-dcp", CONNECTOR.getConfiguration());
            try {
                assertThatNoException().isThrownBy(runtime::boot);
            } finally {
                runtime.shutdown();
            }
        }
    }

    @Nested
    class Daps {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES = new PostgresqlExtension("provider");

        @RegisterExtension
        @Order(2)
        private static final SovityDapsExtension DAPS = new SovityDapsExtension();

        private static final MdsParticipant CONNECTOR = participant("provider");

        @Test
        void mustInitializeConnectorExtensions() {
            var name = CONNECTOR.getName();
            DAPS.dapsKeyPair(name).forEach((key, value) -> VAULT.storeSecret(name, key, value));
            var config = CONNECTOR.getConfiguration()
                    .merge(VAULT.getConfig(name))
                    .merge(POSTGRES.getConfig(name))
                    .merge(DAPS.dapsConfig(name));

            var runtime = launcher("connector-vault-postgresql", config);
            try {
                runtime.boot();

                var extensions = initializedExtensions(runtime);
                assertThat(extensions).containsAll(VAULT_EXTENSIONS);
                assertThat(extensions).containsAll(STORE_EXTENSIONS);
            } finally {
                runtime.shutdown();
            }
        }
    }

    @Nested
    class Dcp {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES = new PostgresqlExtension("wallet", "provider");

        private static final MdsParticipant CONNECTOR = participant("provider");

        // not registered as extension: only its configuration is needed, it has no runtime to boot
        private static final Wallet WALLET = new Wallet(null, new String[0]);

        @Test
        void mustInitializeConnectorExtensions() {
            var name = CONNECTOR.getName();
            var config = CONNECTOR.getConfiguration()
                    .merge(VAULT.getConfig(name))
                    .merge(POSTGRES.getConfig(name));

            var runtime = launcher("connector-vault-postgresql-dcp", config);
            try {
                runtime.boot();

                var extensions = initializedExtensions(runtime);
                assertThat(extensions).containsAll(VAULT_EXTENSIONS);
                assertThat(extensions).containsAll(STORE_EXTENSIONS);
            } finally {
                runtime.shutdown();
            }
        }

        @Test
        void mustInitializeWalletExtensions() {
            var name = "wallet";
            var config = WALLET.configuration()
                    .merge(MdsParticipantFactory.walletConfiguration(POSTGRES))
                    .merge(VAULT.getConfig(name))
                    .merge(POSTGRES.getConfig(name));

            var runtime = launcher("wallet", config);
            try {
                runtime.boot();

                var extensions = initializedExtensions(runtime);
                assertThat(extensions).containsAll(VAULT_EXTENSIONS);
                assertThat(extensions).containsAll(WALLET_EXTENSIONS);
            } finally {
                runtime.shutdown();
            }
        }
    }

    @Nested
    class DataPlane {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES = new PostgresqlExtension("dataplane");

        @Test
        void mustInitializeDataPlaneExtensions() {
            var name = "dataplane";
            var keyPair = Crypto.generateKeyPair();
            Map.of(
                    "signaling-client-secret", "secret",
                    "controlplane-client-secret", "secret",
                    "private-key-alias", Crypto.encode(keyPair.getPrivate()),
                    "public-key-alias", Crypto.encode(keyPair.getPublic())
            ).forEach((key, value) -> VAULT.storeSecret(name, key, value));
            // no control plane management url: the data plane doesn't register itself, so it boots alone
            var config = ConfigFactory.fromMap(Map.ofEntries(
                            entry("edc.component.id", name),
                            entry("edc.participant.id", "provider"),
                            entry("edc.participant.context.id", "provider"),
                            entry("edc.transfer.proxy.token.signer.privatekey.alias", "private-key-alias"),
                            entry("edc.transfer.proxy.token.verifier.publickey.alias", "public-key-alias"),
                            entry("edc.dataplane.signaling.oauth2.token.url", "http://localhost/token"),
                            entry("edc.dataplane.signaling.oauth2.jwks.url", "http://localhost/jwks"),
                            entry("edc.dataplane.signaling.oauth2.issuer", "http://localhost"),
                            entry("edc.dataplane.signaling.oauth2.client.secret.alias", "signaling-client-secret"),
                            entry("edc.dataplane.controlplane.id", "provider"),
                            entry("edc.dataplane.controlplane.oauth2.client.secret.alias", "controlplane-client-secret"),
                            entry("edc.dataplane.controlplane.signaling.url", "http://localhost/signaling")
                    ))
                    .merge(VAULT.getConfig(name))
                    .merge(POSTGRES.getConfig(name));

            var runtime = launcher("data-plane-standalone", config);
            try {
                runtime.boot();

                var extensions = initializedExtensions(runtime);
                assertThat(extensions).containsAll(VAULT_EXTENSIONS);
                assertThat(extensions).containsAll(DATA_PLANE_STORE_EXTENSIONS);
            } finally {
                runtime.shutdown();
            }
        }
    }

    private static MdsParticipant participant(String name) {
        return MdsParticipant.Builder.newInstance().id(name).name(name).build();
    }

    /**
     * The launcher's image, configured like its embedded runtime.
     */
    private static DockerTestRuntime launcher(String launcher, Config config) {
        return new DockerTestRuntime(launcher, launcher)
                .logLevel("DEBUG")
                .configurationProvider(() -> config);
    }

    /**
     * Names of the extensions that got initialized, as logged at DEBUG level by the EDC boot sequence.
     */
    private static Set<String> initializedExtensions(DockerTestRuntime runtime) {
        return runtime.getLogs().lines()
                .map(INITIALIZED::matcher)
                .filter(Matcher::matches)
                .map(matcher -> matcher.group(1).trim())
                .collect(toSet());
    }
}
