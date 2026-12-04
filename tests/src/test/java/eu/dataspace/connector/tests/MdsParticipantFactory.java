package eu.dataspace.connector.tests;

import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import org.eclipse.edc.junit.extensions.EmbeddedRuntime;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;

import java.util.Map;

public interface MdsParticipantFactory {

    static MdsParticipant inMemory(String name) {
        return MdsParticipant.Builder.newInstance()
                .id(name)
                .name(name)
                .runtime(participant -> baseRuntime(name, ":launchers:connector-inmemory", participant)
                        .registerSystemExtension(ServiceExtension.class, participant.seedVaultKeys()))
                .build();
    }

    static MdsParticipant hashicorpVault(String name, VaultExtension vault, SovityDapsExtension daps, PostgresqlExtension postgres) {
        return MdsParticipant.Builder.newInstance()
                .id(name)
                .name(name)
                .runtime(participant -> baseRuntime(name, ":launchers:connector-vault-postgresql", participant)
                        .configurationProvider(MdsParticipantFactory::vaultPostgresqlFeatures)
                        .configurationProvider(() -> vault.getConfig(name))
                        .configurationProvider(() -> daps.dapsConfig(name))
                        .configurationProvider(() -> postgres.getConfig(name))
                )
                .externalVault((key, value) -> vault.storeSecret(name, key, value))
                .bootSecrets(() -> daps.dapsKeyPair(name))
                .build();
    }

    static MdsParticipant hashicorpVaultDcp(String name, VaultExtension vault, PostgresqlExtension postgres, Wallet wallet, LazySupplier<String> issuerDid) {
        var did = wallet.didFor(name).get();
        var stsClientSecretAlias = did + "-sts-client-secret";

        return MdsParticipant.Builder.newInstance()
                .id(did)
                .name(name)
                .runtime(participant -> baseRuntime(name, ":launchers:connector-vault-postgresql-dcp", participant)
                        .configurationProvider(MdsParticipantFactory::vaultPostgresqlFeatures)
                        .configurationProvider(() -> vault.getConfig(name))
                        .configurationProvider(() -> ConfigFactory.fromMap(Map.ofEntries(
                                Map.entry("edc.iam.sts.oauth.client.id", did),
                                Map.entry("edc.iam.sts.oauth.client.secret.alias", stsClientSecretAlias),
                                Map.entry("edc.iam.sts.oauth.token.url", wallet.tokenEndpoint()),
                                Map.entry("edc.iam.trustedissuer.issuer.id", issuerDid.get()),
                                Map.entry("edc.iam.trustedissuer.issuer.supportedtypes", "[\"MembershipCredential\"]"),
                                Map.entry("edc.iam.dcp.scopes.membership.id", "membership"),
                                Map.entry("edc.iam.dcp.scopes.membership.type", "DEFAULT"),
                                Map.entry("edc.iam.dcp.scopes.membership.value", "org.eclipse.dspace.dcp.vc.type:MembershipCredential:read")
                        )))
                        .configurationProvider(() -> postgres.getConfig(name))
                )
                .externalVault((key, value) -> vault.storeSecret(name, key, value))
                .bootSecrets(() -> Map.of(stsClientSecretAlias, wallet.clientCredentials(did).clientSecret()))
                .build();
    }

    static Wallet wallet(PostgresqlExtension postgres, VaultExtension vault, String... participants) {
        var name = "wallet";
        var runtime = new EmbeddedRuntime(name, ":launchers:wallet")
                .configurationProvider(MdsParticipantFactory::vaultPostgresqlFeatures)
                .configurationProvider(() -> vault.getConfig(name))
                .configurationProvider(() -> postgres.getConfig(name))
                .configurationProvider(() -> walletConfiguration(postgres));
        return new Wallet(runtime, participants);
    }

    static Config walletConfiguration(PostgresqlExtension postgres) {
        return ConfigFactory.fromMap(Map.of(
                "eu.dataspace.wallet.postgresql.migration.schema", postgres.getSchema(),
                "edc.sql.schema.autocreate", "false",
                "edc.encryption.strict", "false",
                "edc.iam.accesstoken.jti.validation", "true",
                "edc.did.resolver.cache.expiry", "0" // tests can rotate keys under the same DIDs, don't serve stale DID documents
        ));
    }

    /**
     * The vault-postgresql and wallet launchers select these features in their start script, that embedded runtimes
     * don't go through: select them here as well.
     */
    static Config vaultPostgresqlFeatures() {
        return ConfigFactory.fromMap(Map.of(
                "edc.feature.persistence", "postgres",
                "edc.feature.vault", "hashicorp"
        ));
    }

    private static EmbeddedRuntime baseRuntime(String name, String module, MdsParticipant participant) {
        return new EmbeddedRuntime(name, module)
                .configurationProvider(participant::getConfiguration);
    }
}
