package eu.dataspace.connector.tests.feature;

import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.sas.BlobContainerSasPermission;
import com.azure.storage.blob.sas.BlobServiceSasSignatureValues;
import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.AzuriteExtension;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.SovityDapsExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.DapsTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneDockerTest;
import eu.dataspace.connector.tests.tags.DataPlaneStandaloneTest;
import eu.dataspace.connector.tests.tags.DcpTest;
import eu.dataspace.connector.tests.tags.DockerTest;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.COMPLETED;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class AzureBlobStorageTransferTest {

    private static final AzuriteExtension.Account CONSUMER_AZURITE_ACCOUNT = new AzuriteExtension.Account("consumer", "key1");
    private static final AzuriteExtension.Account PROVIDER_AZURITE_ACCOUNT = new AzuriteExtension.Account("provider", "key2");

    abstract class DapsSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(1)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("provider", "consumer");

        @RegisterExtension
        @Order(2)
        private static final SovityDapsExtension DAPS_EXTENSION = new SovityDapsExtension();

        @RegisterExtension
        @Order(3)
        private static final AzuriteExtension AZURITE_EXTENSION = new AzuriteExtension(CONSUMER_AZURITE_ACCOUNT, PROVIDER_AZURITE_ACCOUNT);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        protected DapsSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), AZURITE_EXTENSION);
        }
    }

    @DapsTest
    @Nested
    class Daps extends DapsSetup {
    }

    @DockerTest
    @Nested
    class DapsDocker extends DapsSetup {
    }

    abstract class DcpSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(3)
        private static final AzuriteExtension AZURITE_EXTENSION = new AzuriteExtension(CONSUMER_AZURITE_ACCOUNT, PROVIDER_AZURITE_ACCOUNT);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        protected DcpSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), AZURITE_EXTENSION);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    @DcpTest
    @Nested
    class Dcp extends DcpSetup {
    }

    @DockerTest
    @Nested
    class DcpDocker extends DcpSetup {
    }

    /**
     * DCP control planes without embedded data plane, whose transfers are run by standalone data planes
     * ({@code data-plane-standalone} launcher), talking to them through the Data Plane Signaling API.
     */
    abstract class DcpStandaloneDataPlaneSetup extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "consumer", "provider", "provider_dataplane", "consumer_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "consumer", "provider");

        @RegisterExtension
        @Order(3)
        private static final AzuriteExtension AZURITE_EXTENSION = new AzuriteExtension(CONSUMER_AZURITE_ACCOUNT, PROVIDER_AZURITE_ACCOUNT);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane PROVIDER_DATA_PLANE = new MdsDataPlane("provider_dataplane", PROVIDER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane CONSUMER_DATA_PLANE = new MdsDataPlane("consumer_dataplane", CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        protected DcpStandaloneDataPlaneSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), AZURITE_EXTENSION);
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(PROVIDER.getId(), PROVIDER.getName());
            ISSUER.registerHolder(CONSUMER.getId(), CONSUMER.getName());
            IDENTITY_HUB.requestCredentialIssuance(PROVIDER.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(CONSUMER.getId(), ISSUER.did().get());
        }
    }

    @DataPlaneStandaloneTest
    @Nested
    class DcpStandaloneDataPlane extends DcpStandaloneDataPlaneSetup {
    }

    @DataPlaneStandaloneDockerTest
    @Nested
    class DcpStandaloneDataPlaneDocker extends DcpStandaloneDataPlaneSetup {
    }

    /**
     * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}), whose transfers are run by an
     * MDS standalone data plane registered on it. The scenarios run with the vanilla connector as provider and as
     * consumer, in the same environment.
     */
    @VanillaEdcTest
    @Nested
    @ParameterizedClass(name = "{0} provider, {1} consumer")
    @MethodSource("directions")
    class Vanilla extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "mds", "vanilla_dataplane");

        @RegisterExtension
        @Order(1)
        private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "mds", "vanilla");

        @RegisterExtension
        @Order(3)
        private static final AzuriteExtension AZURITE_EXTENSION = new AzuriteExtension(CONSUMER_AZURITE_ACCOUNT, PROVIDER_AZURITE_ACCOUNT);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        @RegisterExtension
        @Order(4)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER);

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .configurationProvider(AZURITE_EXTENSION::getConfig);

        Vanilla(Connector provider, Connector consumer) {
            super(provider, consumer, AZURITE_EXTENSION);
        }

        static Stream<Arguments> directions() {
            var mds = Connector.of(MDS);
            var vanilla = Connector.of(VANILLA);
            return Stream.of(arguments(vanilla, mds), arguments(mds, vanilla));
        }

        @BeforeAll
        static void setUp() {
            ISSUER.registerAttestationAndCredentialDefinition();
            ISSUER.registerHolder(MDS.getId(), MDS.getName());
            ISSUER.registerHolder(VANILLA.getId(), VANILLA.getName());
            IDENTITY_HUB.requestCredentialIssuance(MDS.getId(), ISSUER.did().get());
            IDENTITY_HUB.requestCredentialIssuance(VANILLA.getId(), ISSUER.did().get());
        }
    }

    abstract static class Tests {

        private final Connector provider;
        private final Connector consumer;
        private final AzuriteExtension azurite;

        protected Tests(Connector provider, Connector consumer, AzuriteExtension azurite) {
            this.provider = provider;
            this.consumer = consumer;
            this.azurite = azurite;
        }

        @Test
        void transfer() {
            var sourceContainer = UUID.randomUUID().toString();
            var sourceObject = "source-blob";
            var sourceContainerClient = azurite.getClient(PROVIDER_AZURITE_ACCOUNT)
                    .createBlobContainer(sourceContainer);
            var data = "Really important data";
            sourceContainerClient
                    .getBlobClient(sourceObject)
                    .upload(BinaryData.fromString(data));

            provider.storeSecret("azuriteCredentialsProvider", PROVIDER_AZURITE_ACCOUNT.key());

            Map<String, Object> dataAddressProperties = Map.of(
                    EDC_NAMESPACE + "type", "AzureStorage",
                    EDC_NAMESPACE + "keyName", "azuriteCredentialsProvider",
                    EDC_NAMESPACE + "account", PROVIDER_AZURITE_ACCOUNT.name(),
                    EDC_NAMESPACE + "container", sourceContainer,
                    EDC_NAMESPACE + "blobName", sourceObject
            );

            var assetId = provider.createOffer(dataAddressProperties);

            var destinationContainer = UUID.randomUUID().toString();
            var destinationObject = "destination_object";
            var destinationContainerClient = azurite.getClient(CONSUMER_AZURITE_ACCOUNT)
                    .createBlobContainer(destinationContainer);

            Map<String, Object> destination = Map.of(
                    EDC_NAMESPACE + "type", "AzureStorage",
                    EDC_NAMESPACE + "secret", generateSasToken(destinationContainerClient).toString(),
                    EDC_NAMESPACE + "account", CONSUMER_AZURITE_ACCOUNT.name(),
                    EDC_NAMESPACE + "container", destinationContainer,
                    EDC_NAMESPACE + "blobName", destinationObject
            );

            var transferProcessId = consumer.requestAsset(provider, assetId, "AzureStorage-PUSH", destination, JsonValue.EMPTY_JSON_ARRAY);

            consumer.awaitTransfer(transferProcessId, COMPLETED);

            assertThat(destinationContainerClient.getBlobClient(destinationObject).downloadContent().toString()).isEqualTo(data);
        }

        private JsonObject generateSasToken(BlobContainerClient containerClient) {
            var expiryTime = OffsetDateTime.now().plusMinutes(1);
            var signatureValues = new BlobServiceSasSignatureValues(expiryTime, BlobContainerSasPermission.parse("w"));
            var providerSas = containerClient.generateSas(signatureValues);

            return createObjectBuilder()
                    .add("edctype", "dataspaceconnector:azuretoken")
                    .add("sas", "?" + providerSas)
                    .add("expiration", expiryTime.toInstant().toEpochMilli())
                    .build();
        }
    }

}
