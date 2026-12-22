package eu.dataspace.connector.tests;

import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.eclipse.edc.util.io.Ports;

import java.io.StringReader;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

/**
 * Receives the events that a control plane sends to its callback addresses.
 */
public class EventReceiver {

    private final LazySupplier<Integer> port = new LazySupplier<>(Ports::getFreePort);
    private final BlockingQueue<JsonObject> events = new LinkedBlockingDeque<>();
    private WireMockServer server;

    /**
     * The callback address of the receiver. Its port is reserved, not bound, until {@link #start()}.
     */
    public String getUrl() {
        return "http://localhost:" + port.get();
    }

    public void start() {
        server = new WireMockServer(options().port(port.get()));
        server.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        server.addMockServiceRequestListener((request, response) ->
                events.add(Json.createReader(new StringReader(request.getBodyAsString())).readObject()));
        server.start();
    }

    public void stop() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    public void clear() {
        events.clear();
    }

    /**
     * Waits for an event of the type, discarding the ones of other types received before it.
     */
    public JsonObject waitForEvent(String eventType, Duration timeout) {
        try {
            do {
                var event = events.poll(timeout.getSeconds(), TimeUnit.SECONDS);
                if (event == null) {
                    throw new TimeoutException("No event of type " + eventType + " received");
                }
                if (Objects.equals(event.getString("type"), eventType)) {
                    return event;
                }
            } while (true);

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
