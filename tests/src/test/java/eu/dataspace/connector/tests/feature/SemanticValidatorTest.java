package eu.dataspace.connector.tests.feature;

import eu.dataspace.connector.tests.MdsParticipant;
import eu.dataspace.connector.tests.MdsParticipantFactory;
import eu.dataspace.connector.tests.VanillaControlPlane;
import eu.dataspace.connector.tests.Wallet;
import eu.dataspace.connector.tests.extensions.PostgresqlExtension;
import eu.dataspace.connector.tests.extensions.SignalingAuthorizationServerExtension;
import eu.dataspace.connector.tests.extensions.VaultExtension;
import eu.dataspace.connector.tests.tags.VanillaEdcTest;
import io.restassured.response.ValidatableResponse;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.eclipse.edc.junit.utils.LazySupplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static io.restassured.http.ContentType.JSON;
import static jakarta.json.Json.createArrayBuilder;
import static jakarta.json.Json.createObjectBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_CONNECTOR_MANAGEMENT_CONTEXT_V2;
import static org.eclipse.edc.junit.testfixtures.TestUtils.findBuildRoot;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The semantic validation of the asset properties, by an MDS connector (with the MDS semantic validator) and by a
 * vanilla one (with the compact-form MDS asset schema of the documentation, registered through its Management API):
 * both accept and reject the same assets.
 */
public class SemanticValidatorTest {

    private static final Path VOCABULARY_DOCUMENTATION = findBuildRoot().toPath().resolve("docs/usage/mds_features/mds_vocabulary_semantics.md");
    private static final Path ASSET_SCHEMA = findBuildRoot().toPath().resolve("docs/deployment/mds_asset_schema.json");
    private static final Pattern JSON_BLOCK = Pattern.compile("```json\\n(.*?)```", Pattern.DOTALL);
    private static final String MANAGEMENT_CONTEXT = VanillaControlPlane.MDS_MANAGEMENT_CONTEXT;

    @Nested
    class Mds extends Tests {

        @RegisterExtension
        private static final MdsParticipant CONNECTOR = MdsParticipantFactory.inMemory("connector");

        @Override
        protected ValidatableResponse createAsset(JsonObject properties) {
            var asset = createObjectBuilder()
                    .add("@context", MANAGEMENT_CONTEXT)
                    .add("@type", "Asset")
                    .add("properties", properties)
                    .add("dataAddress", createObjectBuilder()
                            .add("type", "HttpData")
                            .add("baseUrl", "https://example.com/"))
                    .build();

            return CONNECTOR.baseManagementRequest()
                    .contentType(JSON)
                    .body(asset.toString())
                    .post("/assets")
                    .then()
                    .log().ifValidationFails();
        }
    }

    @VanillaEdcTest
    @Nested
    class Vanilla extends Tests {

        @RegisterExtension
        @Order(0)
        private static final VaultExtension VAULT_EXTENSION = new VaultExtension();

        @RegisterExtension
        @Order(0)
        private static final PostgresqlExtension POSTGRES_EXTENSION = new PostgresqlExtension("wallet");

        @RegisterExtension
        @Order(1)
        private static final SignalingAuthorizationServerExtension AUTHORIZATION_SERVER = new SignalingAuthorizationServerExtension();

        @RegisterExtension
        @Order(2)
        private static final Wallet IDENTITY_HUB = MdsParticipantFactory.wallet(POSTGRES_EXTENSION, VAULT_EXTENSION, "vanilla");

        @RegisterExtension
        @Order(3)
        private static final VanillaControlPlane VANILLA = new VanillaControlPlane("vanilla", VAULT_EXTENSION, IDENTITY_HUB,
                new LazySupplier<>(() -> "did:web:issuer"), AUTHORIZATION_SERVER);

        /**
         * Registers the asset schema of the documentation, as an operator would: cached as a document, then bound to
         * the assets of the Management API v5.
         */
        @BeforeAll
        static void setUp() throws IOException {
            var schema = Json.createReader(new StringReader(Files.readString(ASSET_SCHEMA))).readObject();
            var schemaUrl = schema.getString("$id");

            VANILLA.client().baseManagementRequest(null)
                    .contentType(JSON)
                    .body(createObjectBuilder()
                            .add("@context", createArrayBuilder().add(EDC_CONNECTOR_MANAGEMENT_CONTEXT_V2))
                            .add("@type", "CachedDocument")
                            .add("url", schemaUrl)
                            .add("documentType", "JSON_SCHEMA")
                            .add("pullStrategy", "NEVER")
                            .add("content", schema)
                            .build().toString())
                    .post("/v5/cacheddocuments")
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200);

            VANILLA.client().baseManagementRequest(null)
                    .contentType(JSON)
                    .body(createObjectBuilder()
                            .add("@context", createArrayBuilder().add(EDC_CONNECTOR_MANAGEMENT_CONTEXT_V2))
                            .add("@type", "SchemaValidatorRegistration")
                            .add("version", "v5")
                            .add("validatedType", "Asset")
                            .add("schema", schemaUrl)
                            .build().toString())
                    .post("/v5/schemavalidators")
                    .then()
                    .log().ifValidationFails()
                    .statusCode(200);
        }

        @Override
        protected ValidatableResponse createAsset(JsonObject properties) {
            var asset = createObjectBuilder()
                    .add("@context", createArrayBuilder().add(EDC_CONNECTOR_MANAGEMENT_CONTEXT_V2).add(MANAGEMENT_CONTEXT))
                    .add("@type", "Asset")
                    .add("properties", properties)
                    .build();

            var context = VANILLA.getParticipantContextId();
            return VANILLA.client().baseManagementRequest(context)
                    .contentType(JSON)
                    .body(asset.toString())
                    .post("/v5/participants/{participantContextId}/assets", context)
                    .then()
                    .log().ifValidationFails();
        }
    }

    abstract static class Tests {

        /**
         * Creates an asset with the properties, written in the terms of the MDS management context.
         */
        protected abstract ValidatableResponse createAsset(JsonObject properties);

        @ParameterizedTest
        @MethodSource("eu.dataspace.connector.tests.feature.SemanticValidatorTest#documentationExamples")
        void shouldAcceptDocumentationExamples(JsonObject properties) {
            createAsset(properties).statusCode(200);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("eu.dataspace.connector.tests.feature.SemanticValidatorTest#assets")
        void shouldValidateAssetProperties(String name, String properties, boolean valid) {
            createAsset(Json.createReader(new StringReader(properties)).readObject()).statusCode(valid ? 200 : 400);
        }
    }

    /**
     * The properties of the JSON examples of the vocabulary documentation: the ones of the complete assets, and the
     * property fragments merged into minimal properties. The block showing the bare context is skipped.
     */
    static Stream<JsonObject> documentationExamples() throws IOException {
        var examples = JSON_BLOCK.matcher(Files.readString(VOCABULARY_DOCUMENTATION)).results()
                .map(match -> Json.createReader(new StringReader(match.group(1))).readObject())
                .filter(example -> !example.keySet().equals(Set.of("@context")))
                .map(example -> example.containsKey("@type") ? example.getJsonObject("properties") : withRequiredProperties(example))
                .toList();
        assertThat(examples).as("JSON examples in %s", VOCABULARY_DOCUMENTATION).isNotEmpty();
        return examples.stream();
    }

    private static JsonObject withRequiredProperties(JsonObject properties) {
        return createObjectBuilder()
                .add("dct:title", "My Asset")
                .add("mobilitydcatap:mobilityTheme", createObjectBuilder()
                        .add("mobilitydcatap-theme:data-content-category", "OTHER"))
                .addAll(createObjectBuilder(properties))
                .build();
    }

    static Stream<Arguments> assets() {
        var required = """
                "dct:title": "My Asset", "mobilitydcatap:mobilityTheme": { "mobilitydcatap-theme:data-content-category": "OTHER" }""";
        return Stream.of(
                asset("required properties", "{ %s }".formatted(required), true),
                asset("every property", """
                        {
                          "dct:title": "My Asset",
                          "dct:description": "Lorem Ipsum ...",
                          "dct:language": "code/EN",
                          "dct:publisher": "https://data-source.my-org/about",
                          "dct:license": "https://data-source.my-org/license",
                          "dct:rightsHolder": "my-sovereign-legal-name",
                          "dct:accessRights": "usage policies and rights",
                          "dct:spatial": { "skos:prefLabel": "my-geo-location", "dct:identifier": ["DE", "DE636"] },
                          "dct:isReferencedBy": "https://data-source.my-org/references",
                          "dct:temporal": { "dcat:startDate": "2024-02-01", "dcat:endDate": "2024-02-10" },
                          "dct:accrualPeriodicity": "every month",
                          "dcat:organization": "Company Name",
                          "dcat:keywords": ["some", "keywords"],
                          "dcat:mediaType": "application/json",
                          "dcat:landingPage": "https://data-source.my-org/docs",
                          "owl:versionInfo": "1.1",
                          "mobilitydcatap:mobilityTheme": {
                            "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS",
                            "mobilitydcatap-theme:data-content-sub-category": "AVAILABILITY_OF_CHARGING_POINTS_FOR_ELECTRIC_VEHICLES"
                          },
                          "mobilitydcatap:mobilityDataStandard": {
                            "@id": "my-data-model-001",
                            "mobilitydcatap:schema": {
                              "dcat:downloadURL": ["https://teamabc.departmentxyz.schema/a", "https://teamabc.departmentxyz.schema/b"],
                              "rdf:Literal": "These reference files are important"
                            }
                          },
                          "mobilitydcatap:transportMode": "BICYCLE",
                          "mobilitydcatap:georeferencingMethod": "my-geo-reference-method",
                          "adms:sample": ["https://teamabc.departmentxyz.sample/a", "https://teamabc.departmentxyz.sample/b"],
                          "additionalProperties": {}
                        }""", true),
                asset("value object literal", """
                        { "dct:title": { "@value": "My Asset", "@language": "en" }, "mobilitydcatap:mobilityTheme": { "mobilitydcatap-theme:data-content-category": { "@value": "OTHER" } } }""", true),
                asset("multi-valued literal", "{ %s, \"dcat:keywords\": [\"one\", \"two\"] }".formatted(required), true),
                asset("nested id", "{ %s, \"mobilitydcatap:mobilityDataStandard\": { \"@id\": \"my-data-model\" } }".formatted(required), true),
                asset("title missing", """
                        { "mobilitydcatap:mobilityTheme": { "mobilitydcatap-theme:data-content-category": "OTHER" } }""", false),
                asset("category missing", """
                        { "dct:title": "My Asset", "mobilitydcatap:mobilityTheme": { "mobilitydcatap-theme:data-content-sub-category": "any" } }""", false),
                asset("property not allowed", "{ %s, \"unsupported\": \"any\" }".formatted(required), false),
                asset("nested property not allowed", "{ %s, \"dct:spatial\": { \"skos:prefLabel\": \"label\", \"dct:unsupported\": \"any\" } }".formatted(required), false),
                asset("literal property is a node", "{ %s, \"dct:publisher\": { \"@id\": \"https://publisher\" } }".formatted(required), false),
                asset("valid transport mode", "{ %s, \"mobilitydcatap:transportMode\": \"BICYCLE\" }".formatted(required), true),
                asset("invalid transport mode", "{ %s, \"mobilitydcatap:transportMode\": \"SPACESHIP\" }".formatted(required), false),
                asset("enumerated term with multiple values", "{ %s, \"mobilitydcatap:transportMode\": [\"BUS\", \"CAR\"] }".formatted(required), false),
                asset("invalid category", theme("{ \"mobilitydcatap-theme:data-content-category\": \"UNKNOWN\" }"), false),
                asset("sub-category of the category", theme("""
                        { "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS", "mobilitydcatap-theme:data-content-sub-category": "AVAILABILITY_OF_CHARGING_POINTS_FOR_ELECTRIC_VEHICLES" }"""), true),
                asset("sub-category of another category", theme("""
                        { "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS", "mobilitydcatap-theme:data-content-sub-category": "LONG_TERM_ROAD_WORKS" }"""), false),
                asset("sub-category of a category without sub-categories", theme("""
                        { "mobilitydcatap-theme:data-content-category": "OTHER", "mobilitydcatap-theme:data-content-sub-category": "LONG_TERM_ROAD_WORKS" }"""), false),
                asset("category and sub-category in different nodes", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS" }, { "mobilitydcatap-theme:data-content-sub-category": "AVAILABILITY_OF_FILLING_STATIONS" } ]"""), true),
                asset("sub-category of another category in a different node", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS" }, { "mobilitydcatap-theme:data-content-sub-category": "LONG_TERM_ROAD_WORKS" } ]"""), false),
                asset("multiple sub-categories of the category", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "FILLING_AND_CHARGING_STATIONS" }, { "mobilitydcatap-theme:data-content-sub-category": "AVAILABILITY_OF_FILLING_STATIONS" }, { "mobilitydcatap-theme:data-content-sub-category": "LOCATION_AND_CONDITIONS_OF_FILLING_STATIONS" } ]"""), true),
                asset("multiple categories", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "OTHER" }, { "mobilitydcatap-theme:data-content-category": "TOLL_INFORMATION" } ]"""), true),
                asset("one of multiple categories invalid", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "OTHER" }, { "mobilitydcatap-theme:data-content-category": "UNKNOWN" } ]"""), false),
                asset("sub-category not of every category", theme("""
                        [ { "mobilitydcatap-theme:data-content-category": "TOLL_INFORMATION" }, { "mobilitydcatap-theme:data-content-category": "FREIGHT_AND_LOGISTICS" }, { "mobilitydcatap-theme:data-content-sub-category": "IDENTIFICATION_OF_TOLLED_ROADS" } ]"""), false)
        );
    }

    private static String theme(String theme) {
        return "{ \"dct:title\": \"My Asset\", \"mobilitydcatap:mobilityTheme\": %s }".formatted(theme);
    }

    private static Arguments asset(String name, String properties, boolean valid) {
        return arguments(name, properties, valid);
    }

}
