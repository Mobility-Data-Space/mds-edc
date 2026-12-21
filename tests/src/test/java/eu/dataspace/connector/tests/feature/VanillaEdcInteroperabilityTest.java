package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.IssuerExtension;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import jakarta.json.JsonValue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.FINALIZED;
import static org.eclipse.edc.connector.controlplane.test.system.utils.Participants.DEFAULT_PROFILE_ID;
import static org.eclipse.edc.connector.controlplane.test.system.utils.PolicyFixtures.policy;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;

/**
 * An MDS connector and a vanilla EDC control plane (see {@link VanillaControlPlane}) in the same DCP dataspace: same
 * issuer, each with its own DID in the MDS wallet.
 */
@VanillaEdcTest
class VanillaEdcInteroperabilityTest {

    @RegisterExtension
    @Order(0)
    private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

    @RegisterExtension
    @Order(0)
    private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("issuer", "wallet", "provider");

    @RegisterExtension
    @Order(1)
    private static final IssuerExtension ISSUER = new IssuerExtension(POSTGRES_EXTENSION, VAULT_EXTENSION);

    @RegisterExtension
    @Order(2)
    private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "provider", "vanilla");

    @RegisterExtension
    @Order(3)
    private static final MdsParticipant MDS_PROVIDER = MdsParticipantFactory.hashicorpVaultDcp("provider", VAULT_EXTENSION, POSTGRES_EXTENSION, IDENTITY_HUB, ISSUER.did());

    @RegisterExtension
    @Order(3)
    private static final VanillaControlPlane VANILLA_CONSUMER = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB, ISSUER.did());

    @BeforeAll
    static void setUp() {
        ISSUER.registerAttestationAndCredentialDefinition();
        ISSUER.registerHolder(MDS_PROVIDER.getId(), MDS_PROVIDER.getName());
        ISSUER.registerHolder(VANILLA_CONSUMER.getDid(), "vanilla");
        IDENTITY_HUB.requestCredentialIssuance(MDS_PROVIDER.getId(), ISSUER.did().get());
        IDENTITY_HUB.requestCredentialIssuance(VANILLA_CONSUMER.getDid(), ISSUER.did().get());
    }

    @Test
    void vanillaConsumer_shouldNegotiateContract_withMdsProvider() {
        var assetId = createOffer(MDS_PROVIDER);
        var client = VANILLA_CONSUMER.client();
        var consumerContext = VANILLA_CONSUMER.getParticipantContextId();

        var dataset = client.fetchDataset(consumerContext, DEFAULT_PROFILE_ID, assetId, MDS_PROVIDER.getProtocolUrl(), MDS_PROVIDER.getId());

        assertThat(dataset.id()).isEqualTo(assetId);
        assertThat(dataset.offers()).isNotEmpty();

        var negotiationId = client.initContractNegotiation(consumerContext, DEFAULT_PROFILE_ID, assetId,
                dataset.offers().getFirst(), MDS_PROVIDER.getProtocolUrl(), MDS_PROVIDER.getId());

        client.waitForContractNegotiationState(consumerContext, negotiationId, FINALIZED.name());

        // the provider negotiation is correlated to the consumer one through the DSP process ids
        assertThat(MDS_PROVIDER.getContractNegotiationsWith(VANILLA_CONSUMER.getDid()))
                .map(JsonValue::asJsonObject)
                .filteredOn(negotiation -> negotiationId.equals(negotiation.getString("correlationId")))
                .singleElement()
                .satisfies(negotiation -> {
                    assertThat(negotiation.getString("state")).isEqualTo(FINALIZED.name());
                    assertThat(negotiation.getString("assetId")).isEqualTo(assetId);
                });
    }

    /**
     * An offer whose policy permits the use with no constraint: the Management API v5 of the vanilla control plane
     * rejects contract requests on a policy with no rule.
     */
    private String createOffer(MdsParticipant provider) {
        var assetId = UUID.randomUUID().toString();
        provider.createAsset(assetId, Map.of(), Map.of(
                EDC_NAMESPACE + "type", "HttpData",
                EDC_NAMESPACE + "baseUrl", "http://localhost/any"
        ));
        var policyId = provider.createPolicyDefinition(policy(List.of(createObjectBuilder().add("action", "use").build())));
        provider.createContractDefinition(assetId, UUID.randomUUID().toString(), policyId, policyId);
        return assetId;
    }

}
