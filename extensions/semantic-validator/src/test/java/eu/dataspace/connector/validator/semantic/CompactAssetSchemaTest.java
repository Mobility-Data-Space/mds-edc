package eu.dataspace.connector.validator.semantic;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static eu.dataspace.connector.validator.semantic.SemanticValidator.MDS_ASSET_SCHEMA;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The compact-form asset schema of the documentation, that a vanilla connector validates the assets with, is the one
 * derived from the expanded-form schema of the semantic validator. How the two forms evaluate the same assets is
 * covered by the end-to-end tests.
 */
class CompactAssetSchemaTest {

    private static final Path COMPACT_SCHEMA = Path.of("../../docs/deployment/mds_asset_schema.json");
    private static final String UPDATE_PROPERTY = "updateDocs";
    private static final String DRAFT_2019_09_META_SCHEMA = "https://json-schema.org/draft/2019-09/schema";

    @Test
    void shouldBeDerivedFromTheSemanticValidatorSchema() throws IOException {
        var expected = new CompactAssetSchemaGenerator().generate(loadExpandedSchema());

        if (System.getProperty(UPDATE_PROPERTY) != null) {
            Files.writeString(COMPACT_SCHEMA, expected);
            return;
        }

        assertThat(Files.readString(COMPACT_SCHEMA))
                .as("%s is out of sync with %s, run `./gradlew :extensions:semantic-validator:test -PupdateDocs` to update it", COMPACT_SCHEMA.getFileName(), MDS_ASSET_SCHEMA)
                .isEqualTo(expected);
    }

    @Test
    void shouldBeValidAgainstMetaSchema() throws IOException {
        var metaSchema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2019_09)
                .getSchema(SchemaLocation.of(DRAFT_2019_09_META_SCHEMA));

        assertThat(metaSchema.validate(Files.readString(COMPACT_SCHEMA), InputFormat.JSON)).isEmpty();
    }

    private static JsonObject loadExpandedSchema() {
        try (var stream = CompactAssetSchemaTest.class.getClassLoader().getResourceAsStream(MDS_ASSET_SCHEMA)) {
            assertThat(stream).as("schema resource %s", MDS_ASSET_SCHEMA).isNotNull();
            return Json.createReader(new StringReader(new String(stream.readAllBytes(), StandardCharsets.UTF_8))).readObject();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
