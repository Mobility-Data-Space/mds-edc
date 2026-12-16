package eu.dataspace.dataplane.observer.remote;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;

/**
 * The endpoint of the control plane callbacks that carry the events to the observer. Requests are authenticated by the
 * shared key the callback sends in the configured header ({@code edc.callback.<id>.auth.key}).
 */
@Path("/observer/events")
public class ObserverEventsApiController {

    private final ControlPlaneEventReceiver receiver;
    private final String authHeader;
    private final Supplier<String> authCode;

    public ObserverEventsApiController(ControlPlaneEventReceiver receiver, String authHeader, Supplier<String> authCode) {
        this.receiver = receiver;
        this.authHeader = authHeader;
        this.authCode = authCode;
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response receive(@Context HttpHeaders headers, String envelope) {
        if (!isAuthorized(headers.getHeaderString(authHeader))) {
            return Response.status(Response.Status.UNAUTHORIZED).build();
        }

        return receiver.receive(envelope)
                .map(v -> Response.noContent().build())
                .orElseThrow(f -> new WebApplicationException(f.getFailureDetail(), Response.Status.BAD_REQUEST));
    }

    private boolean isAuthorized(String provided) {
        var expected = authCode.get();
        return provided != null && expected != null &&
                MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }
}
