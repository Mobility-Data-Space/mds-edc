package eu.dataspace.dataplane.observer.remote;

import com.github.tomakehurst.wiremock.WireMockServer;
import eu.dataspace.dataplane.observer.ObserverConfig;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.monitor.Monitor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.eclipse.edc.http.client.testfixtures.HttpTestUtils.testHttpClient;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ManagementApiObserverControlPlaneTest {

    private final WireMockServer controlPlane = new WireMockServer(options().dynamicPort());
    private final Monitor monitor = mock();
    private final ObserverConfig config = new ObserverConfig("observer-id", "http://observer/protocol", "dataset-id",
            "dataspace-protocol-http:2025-1", "HttpData-PULL", Duration.ofSeconds(30));
    private final ParticipantContext participantContext = ParticipantContext.Builder.newInstance()
            .id("participant-context-id")
            .identity("participant-identity")
            .build();
    private ManagementApiObserverControlPlane client;

    @BeforeEach
    void setUp() {
        controlPlane.start();
        client = new ManagementApiObserverControlPlane(testHttpClient(), controlPlane.baseUrl() + "/management/",
                () -> "api-key", new JacksonTypeManager().getMapper(), Runnable::run, monitor);
    }

    @AfterEach
    void tearDown() {
        controlPlane.stop();
    }

    @Nested
    class HasObserverAgreement {

        @Test
        void shouldReturnTrue_whenFinalizedNegotiationExists() {
            controlPlane.stubFor(post("/management/v4/contractnegotiations/request")
                    .willReturn(okJson("[{\"@id\": \"neg-1\", \"state\": \"TERMINATED\"}, {\"@id\": \"neg-2\", \"state\": \"FINALIZED\"}]")));

            assertThat(client.hasObserverAgreement(config)).isTrue();

            controlPlane.verify(postRequestedFor(urlPathEqualTo("/management/v4/contractnegotiations/request"))
                    .withHeader("x-api-key", equalTo("api-key"))
                    .withRequestBody(equalToJson("""
                            {
                              "@type": "QuerySpec",
                              "filterExpression": [
                                {"operandLeft": "counterPartyId", "operator": "=", "operandRight": "observer-id"},
                                {"operandLeft": "counterPartyAddress", "operator": "=", "operandRight": "http://observer/protocol"},
                                {"operandLeft": "contractAgreement.assetId", "operator": "=", "operandRight": "dataset-id"}
                              ]
                            }
                            """, true, true)));
        }

        @Test
        void shouldReturnFalse_whenNoFinalizedNegotiation() {
            controlPlane.stubFor(post("/management/v4/contractnegotiations/request")
                    .willReturn(okJson("[{\"@id\": \"neg-1\", \"state\": \"TERMINATED\"}]")));

            assertThat(client.hasObserverAgreement(config)).isFalse();
        }

        @Test
        void shouldThrow_whenSearchFails() {
            controlPlane.stubFor(post("/management/v4/contractnegotiations/request").willReturn(aResponse().withStatus(500)));

            assertThatThrownBy(() -> client.hasObserverAgreement(config))
                    .isInstanceOf(EdcException.class)
                    .hasMessageContaining("Cannot setup DFRS observer");
        }
    }

    @Nested
    class NegotiateObserverOffer {

        @Test
        void shouldNegotiateFirstOfferOfDataset() {
            controlPlane.stubFor(post("/management/v4/catalog/dataset/request").willReturn(okJson("""
                    {
                      "@context": {"@vocab": "https://w3id.org/edc/v0.0.1/ns/", "odrl": "http://www.w3.org/ns/odrl/2/"},
                      "@id": "dataset-id",
                      "@type": "Dataset",
                      "hasPolicy": [{"@id": "offer-id", "@type": "Offer", "odrl:target": "any", "permission": [{"action": "use"}]}]
                    }
                    """)));
            controlPlane.stubFor(post("/management/v4/contractnegotiations").willReturn(okJson("{\"@id\": \"negotiation-id\"}")));

            client.negotiateObserverOffer(config, participantContext);

            controlPlane.verify(postRequestedFor(urlPathEqualTo("/management/v4/catalog/dataset/request"))
                    .withRequestBody(equalToJson("""
                            {
                              "@type": "DatasetRequest",
                              "@id": "dataset-id",
                              "counterPartyId": "observer-id",
                              "counterPartyAddress": "http://observer/protocol",
                              "protocol": "dataspace-protocol-http:2025-1"
                            }
                            """, true, true)));
            controlPlane.verify(postRequestedFor(urlPathEqualTo("/management/v4/contractnegotiations"))
                    .withRequestBody(equalToJson("""
                            {
                              "@context": "https://w3id.org/edc/connector/management/v2",
                              "@type": "ContractRequest",
                              "counterPartyAddress": "http://observer/protocol",
                              "protocol": "dataspace-protocol-http:2025-1",
                              "policy": {
                                "@context": {"@vocab": "https://w3id.org/edc/v0.0.1/ns/", "odrl": "http://www.w3.org/ns/odrl/2/"},
                                "@id": "offer-id",
                                "@type": "Offer",
                                "permission": [{"action": "use"}],
                                "http://www.w3.org/ns/odrl/2/assigner": {"@id": "observer-id"},
                                "http://www.w3.org/ns/odrl/2/assignee": {"@id": "participant-identity"},
                                "http://www.w3.org/ns/odrl/2/target": {"@id": "dataset-id"}
                              }
                            }
                            """)));
        }

        @Test
        void shouldLogSevere_whenDatasetHasNoOffers() {
            controlPlane.stubFor(post("/management/v4/catalog/dataset/request")
                    .willReturn(okJson("{\"@id\": \"dataset-id\", \"hasPolicy\": []}")));

            client.negotiateObserverOffer(config, participantContext);

            verify(monitor).severe(anyString(), any(Throwable.class));
            controlPlane.verify(0, postRequestedFor(urlPathEqualTo("/management/v4/contractnegotiations")));
        }

        @Test
        void shouldLogSevere_whenDatasetCannotBeRequested() {
            controlPlane.stubFor(post("/management/v4/catalog/dataset/request").willReturn(aResponse().withStatus(502)));

            client.negotiateObserverOffer(config, participantContext);

            verify(monitor).severe(anyString(), any(Throwable.class));
        }
    }

    @Test
    void initiateObserverTransfer_shouldPostTransferRequest() {
        controlPlane.stubFor(post("/management/v4/transferprocesses").willReturn(okJson("{\"@id\": \"transfer-id\"}")));

        var result = client.initiateObserverTransfer(config, participantContext, "agreement-id");

        assertThat(result).isSucceeded();
        controlPlane.verify(postRequestedFor(urlPathEqualTo("/management/v4/transferprocesses"))
                .withRequestBody(equalToJson("""
                        {
                          "@type": "TransferRequest",
                          "protocol": "dataspace-protocol-http:2025-1",
                          "counterPartyAddress": "http://observer/protocol",
                          "contractId": "agreement-id",
                          "transferType": "HttpData-PULL"
                        }
                        """, true, true)));
    }

    @Test
    void initiateObserverTransfer_shouldFail_whenControlPlaneRejects() {
        controlPlane.stubFor(post("/management/v4/transferprocesses").willReturn(aResponse().withStatus(400)));

        var result = client.initiateObserverTransfer(config, participantContext, "agreement-id");

        assertThat(result).isFailed();
    }

    @Test
    void agreementProviderId_shouldReturnProvider() {
        controlPlane.stubFor(get("/management/v4/contractagreements/agreement-id")
                .willReturn(okJson("{\"@id\": \"agreement-id\", \"providerId\": \"observer-id\"}")));

        assertThat(client.agreementProviderId("agreement-id")).isEqualTo("observer-id");
    }

    @Test
    void agreementProviderId_shouldReturnNull_whenNotFound() {
        controlPlane.stubFor(get("/management/v4/contractagreements/agreement-id").willReturn(notFound()));

        assertThat(client.agreementProviderId("agreement-id")).isNull();
    }

    @Test
    void isConsumerTransferOnAsset_shouldCheckTypeAndAsset() {
        controlPlane.stubFor(get("/management/v4/transferprocesses/consumer")
                .willReturn(okJson("{\"type\": \"CONSUMER\", \"assetId\": \"dataset-id\"}")));
        controlPlane.stubFor(get("/management/v4/transferprocesses/provider")
                .willReturn(okJson("{\"type\": \"PROVIDER\", \"assetId\": \"dataset-id\"}")));
        controlPlane.stubFor(get("/management/v4/transferprocesses/missing").willReturn(notFound()));

        assertThat(client.isConsumerTransferOnAsset("consumer", "dataset-id")).isTrue();
        assertThat(client.isConsumerTransferOnAsset("consumer", "another-asset")).isFalse();
        assertThat(client.isConsumerTransferOnAsset("provider", "dataset-id")).isFalse();
        assertThat(client.isConsumerTransferOnAsset("missing", "dataset-id")).isFalse();
    }
}
