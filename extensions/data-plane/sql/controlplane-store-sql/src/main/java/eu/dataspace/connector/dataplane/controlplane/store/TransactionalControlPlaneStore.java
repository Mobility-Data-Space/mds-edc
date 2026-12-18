package eu.dataspace.connector.dataplane.controlplane.store;

import org.eclipse.dataplane.domain.Result;
import org.eclipse.dataplane.domain.controlplane.ControlPlane;
import org.eclipse.dataplane.store.ControlPlaneStore;
import org.eclipse.edc.transaction.spi.TransactionContext;

import java.util.function.Supplier;

/**
 * Runs every operation of the wrapped store in a transaction: the EDC data sources enlist their connections in the
 * current transaction, and commit them only when it ends. The wrapped store is created at its first use, when the data
 * sources are registered.
 */
class TransactionalControlPlaneStore implements ControlPlaneStore {

    private final Supplier<ControlPlaneStore> storeSupplier;
    private final TransactionContext transactionContext;
    private volatile ControlPlaneStore store;

    TransactionalControlPlaneStore(Supplier<ControlPlaneStore> storeSupplier, TransactionContext transactionContext) {
        this.storeSupplier = storeSupplier;
        this.transactionContext = transactionContext;
    }

    @Override
    public Result<Void> save(ControlPlane controlPlane) {
        return transactionContext.execute(() -> delegate().save(controlPlane));
    }

    @Override
    public Result<ControlPlane> findById(String controlplaneId) {
        return transactionContext.execute(() -> delegate().findById(controlplaneId));
    }

    @Override
    public Result<Void> delete(String id) {
        return transactionContext.execute(() -> delegate().delete(id));
    }

    @Override
    @Deprecated(since = "1.0.0")
    public boolean exists(String controlplaneId) {
        return transactionContext.execute(() -> delegate().exists(controlplaneId));
    }

    private ControlPlaneStore delegate() {
        if (store == null) {
            store = storeSupplier.get();
        }
        return store;
    }
}
