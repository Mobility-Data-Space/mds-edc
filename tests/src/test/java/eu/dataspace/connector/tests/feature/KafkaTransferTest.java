package eu.dataspace.connector.tests.feature;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import eu.dataspace.connector.tests.Connector;
import eu.dataspace.connector.tests.MdsDataPlane;
import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.KafkaEdr;
import eu.dataspace.connector.tests.extensions.KafkaExtension;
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
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.eclipse.edc.json.JacksonTypeManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.concurrent.Executors;

import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.Map.entry;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.STARTED;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.TERMINATED;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.TYPE;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.eclipse.edc.util.io.Ports.getFreePort;

class KafkaTransferTest {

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
        private static final KafkaExtension KAFKA_EXTENSION = new KafkaExtension();

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVault("provider", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION)
                .systemProperties(KAFKA_EXTENSION::getSystemProperties);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVault("consumer", VAULT_EXTENSION, DAPS_EXTENSION, POSTGRES_EXTENSION);

        protected DapsSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), KAFKA_EXTENSION);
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
        private static final KafkaExtension KAFKA_EXTENSION = new KafkaExtension();

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .systemProperties(KAFKA_EXTENSION::getSystemProperties);

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcp("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        protected DcpSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), KAFKA_EXTENSION);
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
        private static final KafkaExtension KAFKA_EXTENSION = new KafkaExtension();

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant PROVIDER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant CONSUMER = MdsParticipantFactory.hashicorpVaultDcpControlPlane("consumer", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane PROVIDER_DATA_PLANE = new MdsDataPlane("provider_dataplane", PROVIDER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .systemProperties(KAFKA_EXTENSION::getSystemProperties);

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane CONSUMER_DATA_PLANE = new MdsDataPlane("consumer_dataplane", CONSUMER, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER);

        protected DcpStandaloneDataPlaneSetup() {
            super(Connector.of(PROVIDER), Connector.of(CONSUMER), KAFKA_EXTENSION);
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
        private static final KafkaExtension KAFKA_EXTENSION = new KafkaExtension();

        @RegisterExtension
        @Order(4)
        private static final MdsParticipant MDS = MdsParticipantFactory.hashicorpVaultDcp("mds", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did())
                .systemProperties(KAFKA_EXTENSION::getSystemProperties);

        @RegisterExtension
        @Order(4)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did(), AUTHORIZATION_SERVER);

        @RegisterExtension
        @Order(5)
        private static final MdsDataPlane VANILLA_DATA_PLANE = new MdsDataPlane("vanilla_dataplane", VANILLA, VAULT_EXTENSION, POSTGRES_EXTENSION, AUTHORIZATION_SERVER)
                .systemProperties(KAFKA_EXTENSION::getSystemProperties);

        Vanilla(Connector provider, Connector consumer) {
            super(provider, consumer, KAFKA_EXTENSION);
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
        private final KafkaExtension kafka;

        protected Tests(Connector provider, Connector consumer, KafkaExtension kafka) {
            this.provider = provider;
            this.consumer = consumer;
            this.kafka = kafka;
        }

        @Test
        void shouldSupportKafkaPullTransfer() throws IOException {
            var topic = "topic-" + UUID.randomUUID();
            var oidcRegisterClientTokenKey = UUID.randomUUID().toString();

            var producer = kafka.initializeKafkaProducer();
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory())
                    .scheduleAtFixedRate(() -> KafkaExtension.sendMessage(producer, topic, "key", "payload"), 0, 1, SECONDS);

            var kafkaAdminPropertiesKey = "kafkaAdminProperties";
            provider.storeSecret(oidcRegisterClientTokenKey, kafka.createInitialAccessToken());
            provider.storeSecret(kafkaAdminPropertiesKey, serializeToString(kafka.getAdminProperties()));

            var dataAddressProperties = createKafkaDataAddress(topic, oidcRegisterClientTokenKey, kafkaAdminPropertiesKey);
            var assetId = provider.createOffer(dataAddressProperties);

            var consumerEdrReceiver = new WireMockServer(WireMockConfiguration.options().port(getFreePort()));
            consumerEdrReceiver.start();
            consumerEdrReceiver.stubFor(post(urlPathEqualTo("/edr")).willReturn(ok()));

            var consumerTransferProcessId = consumer.requestAsset(provider, assetId, "Kafka-PULL", Map.of(), Json.createArrayBuilder()
                    .add(createCallback("http://localhost:%s/edr".formatted(consumerEdrReceiver.port()), true, Set.of("transfer.process.started")))
                    .build());

            consumer.awaitTransfer(consumerTransferProcessId, STARTED);

            var edrRequests = await().until(() -> consumerEdrReceiver.getAllServeEvents().stream()
                    .filter(e -> e.getRequest().getUrl().equals("/edr"))
                    .toList(), it -> !it.isEmpty());
            var objectMapper = new JacksonTypeManager().getMapper();
            var edr = objectMapper.readTree(edrRequests.get(0).getRequest().getBodyAsString()).get("payload").get("dataAddress").get("properties");
            var edrData = objectMapper.convertValue(edr, KafkaEdr.class);

            assertThat(kafka.clientExistsInKeycloak(edrData.clientId())).isTrue();

            var props = deserialize(edrData.kafkaConsumerProperties());
            var kafkaConsumer = new KafkaConsumer<>(props);
            kafkaConsumer.subscribe(List.of(edrData.topic()));

            var records = kafkaConsumer.poll(Duration.ofSeconds(10));
            assertThat(records).isNotEmpty();
            assertThat(records.records(edrData.topic())).isNotEmpty();

            var providerTransferProcessId = provider.correlatedTransferId(consumerTransferProcessId);

            provider.terminateTransfer(providerTransferProcessId);
            provider.awaitTransfer(providerTransferProcessId, TERMINATED);

            await().untilAsserted(() -> {
                assertThatThrownBy(() -> kafkaConsumer.poll(Duration.ZERO)).isInstanceOf(TopicAuthorizationException.class);
            });

            await().untilAsserted(() -> {
                assertThat(kafka.clientExistsInKeycloak(edrData.clientId())).isFalse();
            });
        }

        @Test
        void shouldIncludeOauthbearerExtensionsInEdr() throws IOException {
            var topic = "topic-" + UUID.randomUUID();
            var oidcRegisterClientTokenKey = UUID.randomUUID().toString();
            var oauthbearerExtensions = "logicalCluster=abc123,identityPoolId=pool-xyz";

            var producer = kafka.initializeKafkaProducer();
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory())
                    .scheduleAtFixedRate(() -> KafkaExtension.sendMessage(producer, topic, "key", "payload"), 0, 1, SECONDS);

            var kafkaAdminPropertiesKey = "kafkaAdminProperties-" + UUID.randomUUID();
            provider.storeSecret(oidcRegisterClientTokenKey, kafka.createInitialAccessToken());
            provider.storeSecret(kafkaAdminPropertiesKey, serializeToString(kafka.getAdminProperties()));

            var dataAddressProperties = new HashMap<String, Object>(createKafkaDataAddress(topic, oidcRegisterClientTokenKey, kafkaAdminPropertiesKey));
            dataAddressProperties.put(EDC_NAMESPACE + "kafka.sasl.oauthbearer.extensions", oauthbearerExtensions);

            var assetId = provider.createOffer(dataAddressProperties);

            var consumerEdrReceiver = new WireMockServer(WireMockConfiguration.options().port(getFreePort()));
            consumerEdrReceiver.start();
            consumerEdrReceiver.stubFor(post(urlPathEqualTo("/edr")).willReturn(ok()));

            var consumerTransferProcessId = consumer.requestAsset(provider, assetId, "Kafka-PULL", Map.of(), Json.createArrayBuilder()
                    .add(createCallback("http://localhost:%s/edr".formatted(consumerEdrReceiver.port()), true, Set.of("transfer.process.started")))
                    .build());

            consumer.awaitTransfer(consumerTransferProcessId, STARTED);

            var edrRequests = await().until(() -> consumerEdrReceiver.getAllServeEvents().stream()
                    .filter(e -> e.getRequest().getUrl().equals("/edr"))
                    .toList(), it -> !it.isEmpty());
            var objectMapper = new JacksonTypeManager().getMapper();
            var edr = objectMapper.readTree(edrRequests.get(0).getRequest().getBodyAsString()).get("payload").get("dataAddress").get("properties");
            var edrData = objectMapper.convertValue(edr, KafkaEdr.class);

            var props = deserialize(edrData.kafkaConsumerProperties());
            assertThat(props.getProperty("sasl.oauthbearer.extensions")).isEqualTo(oauthbearerExtensions);

            var providerTransferProcessId = provider.correlatedTransferId(consumerTransferProcessId);

            provider.terminateTransfer(providerTransferProcessId);
            provider.awaitTransfer(providerTransferProcessId, TERMINATED);
        }

        private String serializeToString(Properties properties) {
            try (var writer = new StringWriter()) {
                properties.store(writer, "Serialized kafka admin properties");
                return writer.toString();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        private Map<String, Object> createKafkaDataAddress(String topic, String oidcRegisterClientTokenKey, String kafkaAdminPropertiesKey) {
            return Map.ofEntries(
                    entry(EDC_NAMESPACE + "type", "Kafka"),
                    entry(EDC_NAMESPACE + "kafka.bootstrap.servers", kafka.getBootstrapServers()),
                    entry(EDC_NAMESPACE + "kafka.sasl.mechanism", "OAUTHBEARER"),
                    entry(EDC_NAMESPACE + "kafka.security.protocol", "SASL_PLAINTEXT"),
                    entry(EDC_NAMESPACE + "topic", topic),
                    entry(EDC_NAMESPACE + "oidcDiscoveryUrl", kafka.oidcDiscoveryUrl()),
                    entry(EDC_NAMESPACE + "oidcRegisterClientTokenKey", oidcRegisterClientTokenKey),
                    entry(EDC_NAMESPACE + "kafkaAdminPropertiesKey", kafkaAdminPropertiesKey)
            );
        }

        private JsonObject createCallback(String url, boolean transactional, Set<String> events) {
            return Json.createObjectBuilder()
                    .add(TYPE, "CallbackAddress")
                    .add("transactional", transactional)
                    .add("uri", url)
                    .add("events", events
                            .stream()
                            .collect(Json::createArrayBuilder, JsonArrayBuilder::add, JsonArrayBuilder::add)
                            .build())
                    .build();
        }

        private static Properties deserialize(String serializedProperties) {
            var properties = new Properties();
            try (var reader = new StringReader(serializedProperties)) {
                properties.load(reader);
                return properties;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

}
