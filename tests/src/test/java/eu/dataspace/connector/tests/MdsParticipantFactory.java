package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.runtime.EmbeddedTestRuntime;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import eu.dataspace.connector.tests.runtime.TestRuntime;
import org.eclipse.edc.junit.extensions.ClasspathReader;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;

import java.net.URL;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

public interface MdsParticipantFactory {

    static MdsParticipant inMemory(String name) {
        return MdsParticipant.Builder.newInstance()
                .id(name)
                .name(name)
                .runtime((participant, type) -> {
                    if (type != RuntimeType.EMBEDDED) {
                        throw new IllegalArgumentException("The in-memory connector runs only embedded: its vault cannot be seeded from outside");
                    }
                    return new EmbeddedTestRuntime(name, ":launchers:connector-inmemory")
                            .configurationProvider(participant::getConfiguration)
                            .registerSystemExtension(ServiceExtension.class, participant.seedVaultKeys());
                })
                .build();
    }

    /**
     * A DCP connector without its embedded data plane: its transfers are run by standalone data planes, that register
     * themselves (see {@link MdsDataPlane}). It always runs embedded, as the connector images embed the data plane.
     */
    static MdsParticipant hashicorpVaultDcpControlPlane(String name, VaultExtension vault, PostgresqlExtension postgres, Wallet wallet, LazySupplier<String> issuerDid) {
        return hashicorpVaultDcp(name, vault, postgres, wallet, issuerDid, (type, launcher) -> {
            var classpath = Arrays.stream(ClasspathReader.classpathFor(":launchers:" + launcher))
                    .filter(url -> !isDataPlaneModule(url))
                    .toArray(URL[]::new);
            return new EmbeddedTestRuntime(name, classpath)
                    .configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                            "edc.feature.persistence", "postgres",
                            "edc.feature.vault", "hashicorp"
                    )));
        });
    }

    private static boolean isDataPlaneModule(URL url) {
        var path = url.getPath();
        var dataPlaneLibraries = Set.of("data-plane-spi", "data-plane-util", "aws-spi", "data-plane-kafka-spi");
        return path.contains("/extensions/embedded-data-plane/") ||
                (path.contains("/extensions/data-plane/") && dataPlaneLibraries.stream().noneMatch(library -> path.contains("/" + library + "/")));
    }

    static MdsParticipant hashicorpVault(String name, VaultExtension vault, SovityDapsExtension daps, PostgresqlExtension postgres) {
        return MdsParticipant.Builder.newInstance()
                .id(name)
                .name(name)
                .runtime((participant, type) -> vaultPostgresqlRuntime(type, name, "connector-vault-postgresql")
                        .configurationProvider(participant::getConfiguration)
                        .configurationProvider(() -> vault.getConfig(name))
                        .configurationProvider(() -> daps.dapsConfig(name))
                        .configurationProvider(() -> postgres.getConfig(name))
                )
                .externalVault((key, value) -> vault.storeSecret(name, key, value))
                .bootSecrets(() -> daps.dapsKeyPair(name))
                .build();
    }

    static MdsParticipant hashicorpVaultDcp(String name, VaultExtension vault, PostgresqlExtension postgres, Wallet wallet, LazySupplier<String> issuerDid) {
        return hashicorpVaultDcp(name, vault, postgres, wallet, issuerDid, (type, launcher) -> vaultPostgresqlRuntime(type, name, launcher));
    }

    private static MdsParticipant hashicorpVaultDcp(String name, VaultExtension vault, PostgresqlExtension postgres, Wallet wallet, LazySupplier<String> issuerDid,
                                                    BiFunction<RuntimeType, String, TestRuntime> runtime) {
        var did = wallet.didFor(name).get();
        var stsClientSecretAlias = did + "-sts-client-secret";

        return MdsParticipant.Builder.newInstance()
                .id(did)
                .name(name)
                .runtime((participant, type) -> runtime.apply(type, "connector-vault-postgresql-dcp")
                        .configurationProvider(participant::getConfiguration)
                        .configurationProvider(() -> vault.getConfig(name))
                        .configurationProvider(() -> ConfigFactory.fromMap(Map.ofEntries(
                                Map.entry("edc.iam.sts.oauth.client.id", did),
                                Map.entry("edc.iam.sts.oauth.client.secret.alias", stsClientSecretAlias),
                                Map.entry("edc.iam.sts.oauth.token.url", wallet.tokenEndpoint()),
                                Map.entry("edc.iam.trustedissuer.issuer.id", issuerDid.get()),
                                Map.entry("edc.iam.trustedissuer.issuer.supportedtypes", "[\"MembershipCredential\", \"GroupMembershipCredential\"]"),
                                Map.entry("edc.iam.dcp.scopes.membership.id", "membership"),
                                Map.entry("edc.iam.dcp.scopes.membership.type", "DEFAULT"),
                                Map.entry("edc.iam.dcp.scopes.membership.value", "org.eclipse.dspace.dcp.vc.type:MembershipCredential:read"),
                                // the GroupMembershipCredential is presented only on the requests on a policy with an MDS Group constraint
                                Map.entry("edc.iam.dcp.scopes.group.id", "group"),
                                Map.entry("edc.iam.dcp.scopes.group.type", "POLICY"),
                                Map.entry("edc.iam.dcp.scopes.group.prefix.mapping", "https://w3id.org/mobility-dataspace/2026/1/policy/Group"),
                                Map.entry("edc.iam.dcp.scopes.group.value", "org.eclipse.dspace.dcp.vc.type:GroupMembershipCredential:read")
                        )))
                        .configurationProvider(() -> postgres.getConfig(name))
                )
                .externalVault((key, value) -> vault.storeSecret(name, key, value))
                .bootSecrets(() -> Map.of(stsClientSecretAlias, wallet.clientCredentials(did).clientSecret()))
                .build();
    }

    static Wallet wallet(PostgresqlExtension postgres, VaultExtension vault, String... participants) {
        var name = "wallet";
        return new Wallet(type -> vaultPostgresqlRuntime(type, name, "wallet")
                .configurationProvider(() -> vault.getConfig(name))
                .configurationProvider(() -> postgres.getConfig(name))
                .configurationProvider(() -> walletConfiguration(postgres)), participants);
    }

    static Config walletConfiguration(PostgresqlExtension postgres) {
        return ConfigFactory.fromMap(Map.of(
                "eu.dataspace.wallet.postgresql.migration.schema", postgres.getSchema(),
                "edc.sql.schema.autocreate", "false",
                "edc.encryption.strict", "false",
                "edc.iam.accesstoken.jti.validation", "true",
                "edc.did.resolver.cache.expiry", "0", // tests can rotate keys under the same DIDs, don't serve stale DID documents
                // present VCDM 2.0 credentials as plain VP JWTs (VC-JOSE-COSE), as the DCP TCK expects, instead of an
                // EnvelopedVerifiablePresentation: the EDC verifier accepts both
                "edc.iam.presentation.vcdm20.plain.enabled", "true"
        ));
    }

    /**
     * The vault-postgresql and wallet launchers select the postgres persistence and the hashicorp vault features in
     * their start script, that the Docker image goes through but embedded runtimes don't: select them here for the
     * latter, so that the Docker runtimes keep verifying the image's own defaults.
     */
    static TestRuntime vaultPostgresqlRuntime(RuntimeType type, String name, String launcher) {
        var runtime = TestRuntime.create(type, name, launcher);
        if (type == RuntimeType.EMBEDDED) {
            runtime.configurationProvider(() -> ConfigFactory.fromMap(Map.of(
                    "edc.feature.persistence", "postgres",
                    "edc.feature.vault", "hashicorp"
            )));
        }
        return runtime;
    }
}
