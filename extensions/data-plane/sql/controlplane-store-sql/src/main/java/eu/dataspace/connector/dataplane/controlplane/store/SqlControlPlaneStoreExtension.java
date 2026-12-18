package eu.dataspace.connector.dataplane.controlplane.store;

import org.eclipse.dataplane.store.ControlPlaneStore;
import org.eclipse.dataplane.store.postgresql.PostgresControlPlaneStore;
import org.eclipse.edc.runtime.metamodel.annotation.Extension;
import org.eclipse.edc.runtime.metamodel.annotation.Inject;
import org.eclipse.edc.runtime.metamodel.annotation.Provider;
import org.eclipse.edc.runtime.metamodel.annotation.Setting;
import org.eclipse.edc.spi.system.ServiceExtension;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.transaction.datasource.spi.DataSourceRegistry;
import org.eclipse.edc.transaction.spi.TransactionContext;

/**
 * Persists the control planes registered on the Data Plane SDK, so they survive the data plane restarts, with the SDK
 * Postgres store.
 */
@Extension(value = SqlControlPlaneStoreExtension.NAME)
public class SqlControlPlaneStoreExtension implements ServiceExtension {

    static final String NAME = "SQL Signaling Control Plane Store";

    @Setting(key = "edc.sql.store.signaling.controlplane.datasource",
            description = "Datasource name for the SQL signaling control plane store",
            defaultValue = DataSourceRegistry.DEFAULT_DATASOURCE)
    private String dataSourceName;

    @Inject
    private DataSourceRegistry dataSourceRegistry;
    @Inject
    private TransactionContext transactionContext;
    @Inject
    private TypeManager typeManager;

    @Override
    public String name() {
        return NAME;
    }

    @Provider
    public ControlPlaneStore controlPlaneStore() {
        return new TransactionalControlPlaneStore(
                () -> new PostgresControlPlaneStore(typeManager.getMapper(), dataSourceRegistry.resolve(dataSourceName)),
                transactionContext);
    }
}
