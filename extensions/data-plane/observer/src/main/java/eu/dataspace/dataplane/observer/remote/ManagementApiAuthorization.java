package eu.dataspace.dataplane.observer.remote;

import org.eclipse.edc.spi.result.Result;

import java.util.Map;

/**
 * The headers that authorize a call to the control plane management API.
 */
@FunctionalInterface
public interface ManagementApiAuthorization {

    /**
     * The headers to add to the request, failure if they cannot be obtained.
     */
    Result<Map<String, String>> headers();
}
