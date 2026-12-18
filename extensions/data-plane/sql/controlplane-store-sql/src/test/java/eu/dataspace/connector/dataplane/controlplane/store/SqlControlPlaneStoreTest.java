package eu.dataspace.connector.dataplane.controlplane.store;

import org.eclipse.dataplane.domain.controlplane.ControlPlane;
import org.eclipse.dataplane.domain.registration.AuthorizationProfile;
import org.eclipse.dataplane.exception.ResourceNotFoundException;
import org.eclipse.dataplane.store.postgresql.PostgresControlPlaneStore;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.sql.testfixtures.PostgresqlStoreSetupExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SDK Postgres store, through the EDC data source and transaction context, with the schema of the migration.
 */
class SqlControlPlaneStoreTest {

    @RegisterExtension
    static PostgresqlStoreSetupExtension extension = new PostgresqlStoreSetupExtension("postgres:18.1");

    private TransactionalControlPlaneStore store;

    @BeforeEach
    void setUp(PostgresqlStoreSetupExtension extension) throws IOException {
        store = new TransactionalControlPlaneStore(() -> new PostgresControlPlaneStore(new JacksonTypeManager().getMapper(),
                extension.getDataSourceRegistry().resolve(extension.getDatasourceName())), extension.getTransactionContext());
        try (var schema = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("migrations/connector/V1_15_0__Add_Signaling_ControlPlane.sql"))) {
            extension.runQuery(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void tearDown(PostgresqlStoreSetupExtension extension) {
        extension.runQuery("DROP TABLE control_planes CASCADE");
    }

    @Test
    void shouldSaveAndFind() {
        var controlPlane = ControlPlane.newInstance()
                .id("control-plane")
                .endpoint(URI.create("http://control-plane/signaling"))
                .authorization(new AuthorizationProfile("oauth2_client_credentials").withAttribute("key", "value"))
                .build();

        assertThat(store.save(controlPlane).succeeded()).isTrue();

        var found = store.findById("control-plane");
        assertThat(found.succeeded()).isTrue();
        assertThat(found.getContent().getEndpoint()).isEqualTo(URI.create("http://control-plane/signaling"));
        assertThat(found.getContent().getAuthorization().getType()).isEqualTo("oauth2_client_credentials");
        assertThat(found.getContent().getAuthorization().stringAttribute("key")).isEqualTo("value");
    }

    @Test
    void shouldReplace_whenAlreadyExists() {
        store.save(ControlPlane.newInstance().id("control-plane").endpoint(URI.create("http://old")).build());
        store.save(ControlPlane.newInstance().id("control-plane").endpoint(URI.create("http://new")).build());

        assertThat(store.findById("control-plane").getContent().getEndpoint()).isEqualTo(URI.create("http://new"));
    }

    @Test
    void findById_shouldFail_whenNotFound() {
        var result = store.findById("unknown");

        assertThat(result.failed()).isTrue();
        assertThat(result.getException()).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void shouldDelete() {
        store.save(ControlPlane.newInstance().id("control-plane").endpoint(URI.create("http://control-plane")).build());

        assertThat(store.delete("control-plane").succeeded()).isTrue();
        assertThat(store.findById("control-plane").failed()).isTrue();
    }

    @Test
    void delete_shouldFail_whenNotFound() {
        assertThat(store.delete("unknown").failed()).isTrue();
    }
}
