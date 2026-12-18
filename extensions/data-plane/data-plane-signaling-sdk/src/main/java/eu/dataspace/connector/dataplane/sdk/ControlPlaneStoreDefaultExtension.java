package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.store.ControlPlaneStore;
import org.eclipse.dataplane.store.InMemoryControlPlaneStore;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Provider;
import org.eclipse.edc.spi.system.ServiceExtension;
import tools.jackson.databind.json.JsonMapper;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES;

/**
 * Keeps the control planes registered on the data plane in memory, when no persistent {@link ControlPlaneStore} is
 * available: they are lost at every restart.
 */
@Extension(ControlPlaneStoreDefaultExtension.NAME)
public class ControlPlaneStoreDefaultExtension implements ServiceExtension {

    public static final String NAME = "Data Plane Signaling SDK Control Plane Store Default";

    @Override
    public String name() {
        return NAME;
    }

    @Provider(isDefault = true)
    public ControlPlaneStore inMemoryControlPlaneStore() {
        var objectMapper = JsonMapper.builder()
                .configure(FAIL_ON_UNKNOWN_PROPERTIES, false)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(NON_NULL))
                .build();
        return new InMemoryControlPlaneStore(objectMapper);
    }
}
