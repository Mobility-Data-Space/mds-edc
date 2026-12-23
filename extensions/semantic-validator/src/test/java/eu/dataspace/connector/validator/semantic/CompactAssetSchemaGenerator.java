package eu.dataspace.connector.validator.semantic;

import jakarta.json.Json;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static java.util.Map.entry;

/**
 * Derives, from the expanded-form schema of the semantic validator, the compact-form one: the same rules on the asset
 * properties as a client writes them in the terms of the MDS management context, before the JSON-LD expansion.
 * <ul>
 *     <li>the IRIs of the properties become their prefixed terms, the EDC ones are the vocabulary of the asset properties</li>
 *     <li>a literal is a value, a value object or an array of them</li>
 *     <li>a node is an object or an array of objects</li>
 * </ul>
 * The schema uses the dialect of the EDC Management API schemas (draft 2019-09), the only one their validators load.
 */
class CompactAssetSchemaGenerator {

    static final String COMPACT_SCHEMA_ID = "https://w3id.org/mobility-dataspace/connector/schema/asset-compact-v1.json";
    private static final String EDC = "https://w3id.org/edc/v0.0.1/ns/";
    private static final List<Map.Entry<String, String>> PREFIXES = List.of( // longest namespace first
            entry("https://w3id.org/mobilitydcat-ap/mobility-theme/", "mobilitydcatap-theme:"),
            entry("https://w3id.org/mobilitydcat-ap/", "mobilitydcatap:"),
            entry("http://purl.org/dc/terms/", "dct:"),
            entry("http://www.w3.org/ns/dcat#", "dcat:"),
            entry("http://www.w3.org/2002/07/owl#", "owl:"),
            entry("http://www.w3.org/ns/adms#", "adms:"),
            entry("http://www.w3.org/2004/02/skos/core#", "skos:"),
            entry("http://www.w3.org/2000/01/rdf-schema#", "rdf:"),
            entry(EDC, ""));
    private static final int WIDTH = 120;

    /**
     * The value checks of the enumerated terms, referenced from the rules.
     */
    private final Map<String, Object> definitions = new LinkedHashMap<>();
    private String property;
    private String category;

    String generate(JsonObject expanded) {
        var scalar = Map.<String, Object>of("type", List.of("string", "number", "boolean"));
        var valueObject = object(
                "type", "object",
                "required", List.of("@value"),
                "properties", object("@value", true, "@type", object("type", "string"), "@language", object("type", "string")),
                "additionalProperties", false);

        var defs = new LinkedHashMap<String, Object>();
        defs.put("literal", object("anyOf", List.of(scalar, valueObject,
                object("type", "array", "minItems", 1, "items", object("anyOf", List.of(scalar, valueObject))))));
        defs.put("singleLiteral", object("anyOf", List.of(scalar, valueObject,
                object("type", "array", "minItems", 1, "maxItems", 1, "items", object("anyOf", List.of(scalar, valueObject))))));
        defs.put("assetProperties", convert(toJava(expanded.getJsonObject("$defs").getJsonObject("assetProperties")), Mode.PLAIN));
        defs.putAll(definitions);

        var compact = object(
                "$schema", "https://json-schema.org/draft/2019-09/schema",
                "$id", COMPACT_SCHEMA_ID,
                "title", "MDS Asset (compact form)",
                "description", "Semantic constraints on MDS Asset properties, on the compact JSON-LD form of a Management API " +
                        "request: the property terms are the ones of the MDS management context " +
                        "(https://w3id.org/mobility-dataspace/connector/management/v1). Same rules as the expanded-form " +
                        "schema the MDS connector validates assets with. Generated, do not edit: run " +
                        "`./gradlew :extensions:semantic-validator:test -PupdateDocs`.",
                "type", "object",
                "properties", object("properties", object("$ref", "#/$defs/assetProperties")),
                "$defs", defs);
        return dump(compact, 0) + "\n";
    }

    private enum Mode { PLAIN, OBJECT, ARRAY }

    @SuppressWarnings("unchecked")
    private Object convert(Object node, Mode mode) {
        if (node instanceof List<?> list) {
            return list.stream().map(it -> convert(it, mode)).toList();
        }
        if (!(node instanceof Map<?, ?>)) {
            return node;
        }
        var map = (Map<String, Object>) node;

        var constraint = valueConstraint(map);
        if (constraint != null) {
            var rest = new LinkedHashMap<>(map);
            rest.remove("items");
            if (rest.isEmpty()) {
                return values((Map<String, Object>) convert(constraint, Mode.PLAIN));
            }
            return object("allOf", List.of(convert(rest, Mode.PLAIN), values((Map<String, Object>) convert(constraint, Mode.PLAIN))));
        }

        if (isNodeArray(map) && mode == Mode.PLAIN) {
            return object("if", object("type", "object"), "then", nodeForm(map, Mode.OBJECT), "else", nodeForm(map, Mode.ARRAY));
        }

        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, value) -> {
            switch (key) {
                case "properties" -> {
                    var converted = new LinkedHashMap<String, Object>();
                    ((Map<String, Object>) value).forEach((iri, schema) -> {
                        var previous = property;
                        property = term(iri);
                        converted.put(term(iri), convert(schema, Mode.PLAIN));
                        if (iri.startsWith(EDC)) {
                            // the EDC terms are the vocabulary of the asset properties, but can also be written with their prefix
                            converted.put("edc:" + term(iri), converted.get(term(iri)));
                        }
                        property = previous;
                    });
                    result.put(key, converted);
                }
                case "required" -> result.put(key, ((List<String>) value).stream().map(CompactAssetSchemaGenerator::term).toList());
                case "$defs", "definitions" -> {
                    var converted = new LinkedHashMap<String, Object>();
                    ((Map<String, Object>) value).forEach((name, schema) -> converted.put(name, convert(schema, Mode.PLAIN)));
                    result.put(key, converted);
                }
                default -> result.put(key, convert(value, mode));
            }
        });
        return result;
    }

    /**
     * A node array of the expanded form, written as a single object or as an array of objects.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> nodeForm(Map<String, Object> node, Mode mode) {
        var rules = (List<Map<String, Object>>) node.get("allOf");
        if (mode == Mode.ARRAY) {
            var form = new LinkedHashMap<String, Object>();
            form.put("type", "array");
            form.put("items", convert(node.get("items"), Mode.PLAIN));
            for (var key : List.of("minItems", "maxItems")) {
                if (node.containsKey(key)) {
                    form.put(key, node.get(key));
                }
            }
            if (rules != null) {
                form.put("allOf", rules.stream().map(rule -> withCategory(rule, this::arrayRule)).toList());
            }
            return form;
        }
        var form = new LinkedHashMap<>((Map<String, Object>) convert(node.get("items"), Mode.PLAIN));
        if (rules != null) {
            form.put("allOf", rules.stream().map(rule -> withCategory(rule, this::objectRule)).toList());
        }
        return form;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> arrayRule(Map<String, Object> rule) {
        var result = new LinkedHashMap<String, Object>();
        rule.forEach((key, value) -> result.put(key, switch (key) {
            case "if", "then", "else" -> arrayRule((Map<String, Object>) value);
            default -> convert(value, Mode.PLAIN);
        }));
        return result;
    }

    /**
     * On a single node, {@code contains} and {@code items} both apply to the node itself.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> objectRule(Map<String, Object> rule) {
        var result = new LinkedHashMap<String, Object>();
        rule.forEach((key, value) -> {
            switch (key) {
                case "contains", "items" -> ((List<Object>) result.computeIfAbsent("allOf", k -> new ArrayList<>())).add(convert(value, Mode.PLAIN));
                case "if", "then", "else" -> result.put(key, objectRule((Map<String, Object>) value));
                default -> result.put(key, convert(value, Mode.PLAIN));
            }
        });
        return result;
    }

    /**
     * The category a sub-category rule applies to: the const of its condition.
     */
    private Map<String, Object> withCategory(Map<String, Object> rule, Function<Map<String, Object>, Map<String, Object>> converter) {
        var consts = new ArrayList<String>();
        collectConsts(rule.get("if"), consts);
        category = consts.isEmpty() ? null : consts.get(0);
        try {
            return converter.apply(rule);
        } finally {
            category = null;
        }
    }

    private static void collectConsts(Object value, List<String> consts) {
        if (value instanceof Map<?, ?> map) {
            if (map.get("const") instanceof String constant) {
                consts.add(constant);
            }
            map.values().forEach(child -> collectConsts(child, consts));
        } else if (value instanceof List<?> list) {
            list.forEach(child -> collectConsts(child, consts));
        }
    }

    /**
     * The value checks of the enumerated terms go to the definitions, named after the term (and the category they are about).
     */
    private Map<String, Object> values(Map<String, Object> scalar) {
        var name = property.substring(property.lastIndexOf(':') + 1);
        if (scalar.containsKey("const")) {
            name = "%s-is-%s".formatted(name, scalar.get("const"));
        } else if (category != null) {
            name = "%s-of-%s".formatted(name, category);
        }
        if (scalar.containsKey("enum")) {
            define(name + "-values", scalar);
            scalar = object("$ref", "#/$defs/%s-values".formatted(name));
        }
        define(name, wrap(scalar));
        return object("$ref", "#/$defs/%s".formatted(name));
    }

    private void define(String name, Object schema) {
        var existing = definitions.putIfAbsent(name, schema);
        if (existing != null && !existing.equals(schema)) {
            throw new IllegalStateException("Two different definitions named " + name);
        }
    }

    /**
     * A compact literal whose values satisfy the scalar schema: a value, a value object, or an array of them.
     */
    private static Map<String, Object> wrap(Map<String, Object> scalar) {
        var valueObject = object("type", "object", "required", List.of("@value"), "properties", object("@value", scalar));
        return object("anyOf", List.of(scalar, valueObject, object("type", "array", "items", object("anyOf", List.of(scalar, valueObject)))));
    }

    /**
     * The constraint an expanded schema puts on the {@code @value} of a literal, if any.
     */
    @SuppressWarnings("unchecked")
    private static Object valueConstraint(Map<String, Object> node) {
        if (node.get("items") instanceof Map<?, ?> items && items.keySet().equals(java.util.Set.of("properties"))
                && items.get("properties") instanceof Map<?, ?> properties && properties.keySet().equals(java.util.Set.of("@value"))) {
            return ((Map<String, Object>) properties).get("@value");
        }
        return null;
    }

    private static boolean isNodeArray(Map<String, Object> node) {
        return "array".equals(node.get("type")) && node.get("items") instanceof Map<?, ?> items && "object".equals(items.get("type"));
    }

    private static String term(String iri) {
        if (iri.startsWith("@")) {
            return iri;
        }
        return PREFIXES.stream()
                .filter(prefix -> iri.startsWith(prefix.getKey()))
                .findFirst()
                .map(prefix -> prefix.getValue() + iri.substring(prefix.getKey().length()))
                .orElseThrow(() -> new IllegalArgumentException("No prefix for " + iri));
    }

    private static Map<String, Object> object(Object... entries) {
        var map = new LinkedHashMap<String, Object>();
        for (var i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    private static Object toJava(JsonValue value) {
        return switch (value.getValueType()) {
            case OBJECT -> {
                var map = new LinkedHashMap<String, Object>();
                value.asJsonObject().forEach((key, child) -> map.put(key, toJava(child)));
                yield map;
            }
            case ARRAY -> value.asJsonArray().stream().map(CompactAssetSchemaGenerator::toJava).toList();
            case STRING -> ((JsonString) value).getString();
            case NUMBER -> ((JsonNumber) value).intValueExact();
            case TRUE -> true;
            case FALSE -> false;
            case NULL -> null;
        };
    }

    /**
     * JSON with the nodes that fit in a line on a single line, and the arrays of values packed in lines.
     */
    private static String dump(Object node, int indent) {
        var inline = inline(node);
        var empty = node instanceof Map<?, ?> map && map.isEmpty() || node instanceof List<?> list && list.isEmpty();
        if (inline.length() + indent <= WIDTH || !(node instanceof Map<?, ?> || node instanceof List<?>) || empty) {
            return inline;
        }
        var pad = " ".repeat(indent);
        var inner = " ".repeat(indent + 2);
        if (node instanceof Map<?, ?> map) {
            var entries = new ArrayList<String>();
            map.forEach((key, value) -> entries.add(inner + quote((String) key) + ": " + dump(value, indent + 2)));
            return "{\n" + String.join(",\n", entries) + "\n" + pad + "}";
        }
        var list = (List<?>) node;
        if (list.stream().noneMatch(value -> value instanceof Map<?, ?> || value instanceof List<?>)) {
            var rows = new ArrayList<List<String>>();
            var row = new ArrayList<String>();
            for (var value : list) {
                var candidate = new ArrayList<>(row);
                candidate.add(inline(value));
                if (!row.isEmpty() && inner.length() + String.join(", ", candidate).length() + 1 > WIDTH) {
                    rows.add(row);
                    candidate = new ArrayList<>(List.of(inline(value)));
                }
                row = candidate;
            }
            rows.add(row);
            return "[\n" + String.join(",\n", rows.stream().map(it -> inner + String.join(", ", it)).toList()) + "\n" + pad + "]";
        }
        return "[\n" + String.join(",\n", list.stream().map(value -> inner + dump(value, indent + 2)).toList()) + "\n" + pad + "]";
    }

    private static String inline(Object node) {
        if (node instanceof Map<?, ?> map) {
            var entries = new ArrayList<String>();
            map.forEach((key, value) -> entries.add(quote((String) key) + ": " + inline(value)));
            return "{" + String.join(", ", entries) + "}";
        }
        if (node instanceof List<?> list) {
            return "[" + String.join(", ", list.stream().map(CompactAssetSchemaGenerator::inline).toList()) + "]";
        }
        if (node instanceof String string) {
            return quote(string);
        }
        return Objects.toString(node);
    }

    private static String quote(String value) {
        return Json.createValue(value).toString();
    }
}
