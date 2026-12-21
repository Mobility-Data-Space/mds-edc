package eu.dataspace.connector.tests;

import java.net.URI;
import java.util.Map;

/**
 * A control plane that a standalone data plane ({@link MdsDataPlane}) can belong to, talking to it through the Data
 * Plane Signaling API: an MDS connector or a vanilla EDC control plane.
 */
public interface SignalingControlPlane {

    /**
     * The name of the participant, also the vault folder the data plane shares with the control plane.
     */
    String getName();

    /**
     * The participant id (e.g. its DID).
     */
    String getId();

    /**
     * The participant context the data plane works for, that also identifies the control plane on the data plane.
     */
    String getParticipantContextId();

    /**
     * The control plane signaling API, that the data planes call back.
     */
    URI getSignalingEndpoint();

    /**
     * Register a data plane through the control plane management API.
     *
     * @param registration the registration: data plane id, endpoint, transfer types ("profiles"), labels and
     *                     authorization profile
     */
    void registerDataPlane(Map<String, Object> registration);
}
