package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import java.util.Objects;
import java.util.Optional;

/**
 * The two contract schemas ({@code scan-result.schema.json} 2.0.0 and {@code
 * target-manifest.schema.json} 1.0.0), compiled once from caller-supplied bytes (Req 3.1, 3.8). No
 * path is hard-coded; the caller reads the files from {@code Source/contracts}.
 *
 * <p>Compilation uses {@code com.networknt:json-schema-validator} 2.0.8:
 *
 * <ul>
 *   <li>{@link SchemaRegistry#withDefaultDialect(SpecificationVersion, java.util.function.Consumer)}
 *       with {@link SpecificationVersion#DRAFT_2020_12}. Each schema must also declare the Draft
 *       2020-12 dialect in {@code $schema}; any other dialect is rejected, so the library never
 *       falls back to a different draft.
 *   <li>{@link SchemaRegistryConfig.Builder#formatAssertionsEnabled(Boolean)} {@code true}, so
 *       {@code format} ({@code uuid}, {@code date-time}, {@code uri}) is asserted rather than
 *       collected as an annotation (Req 3.14), matching Ajv with {@code ajv-formats} in {@code
 *       validate.ts}.
 *   <li>Instance locations reported as JSON Pointers ({@link PathType#JSON_POINTER}); all errors
 *       collected (not fail-fast), like Ajv {@code allErrors}.
 *   <li>Remote resource fetching disabled: the contract schemas use only local {@code #/$defs}
 *       references, and the Draft 2020-12 meta-schema is built into the library.
 * </ul>
 *
 * Any failure (unparsable bytes, wrong dialect, compile error) throws {@link
 * TrustedConfigurationException} with code {@link
 * TrustedConfigurationException#CONTRACT_SCHEMA_INVALID}.
 */
public final class ContractSchemas {

  private final Schema scanResultSchema;
  private final Schema manifestSchema;

  private ContractSchemas(Schema scanResultSchema, Schema manifestSchema) {
    this.scanResultSchema = scanResultSchema;
    this.manifestSchema = manifestSchema;
  }

  /** Compiles both contract schemas. */
  public static ContractSchemas load(byte[] scanResultSchema, byte[] manifestSchema) {
    Objects.requireNonNull(scanResultSchema, "scanResultSchema");
    Objects.requireNonNull(manifestSchema, "manifestSchema");
    SchemaRegistry registry = newRegistry();
    return new ContractSchemas(
        compile(registry, scanResultSchema, "scan-result schema"),
        compile(registry, manifestSchema, "target-manifest schema"));
  }

  /** Compiled {@code scan-result.schema.json}. */
  Schema scanResult() {
    return scanResultSchema;
  }

  /** Compiled {@code target-manifest.schema.json}. */
  Schema manifest() {
    return manifestSchema;
  }

  private static SchemaRegistry newRegistry() {
    SchemaRegistryConfig config =
        SchemaRegistryConfig.builder()
            .formatAssertionsEnabled(true)
            .pathType(PathType.JSON_POINTER)
            .failFast(false)
            .preloadSchema(true)
            .build();
    return SchemaRegistry.withDefaultDialect(
        SpecificationVersion.DRAFT_2020_12,
        builder ->
            builder
                .schemaRegistryConfig(config)
                .schemaLoader(loader -> loader.fetchRemoteResources(false)));
  }

  private static Schema compile(SchemaRegistry registry, byte[] bytes, String name) {
    JsonNode node;
    try {
      node = StrictJson.parse(bytes);
    } catch (UnparsableJsonException e) {
      throw invalid(name + " is unparsable: " + e.getMessage(), e);
    }
    if (!node.isObject()) {
      throw invalid(name + " is not a JSON object", null);
    }
    Optional<SpecificationVersion> declared = SpecificationVersion.fromSchemaNode(node);
    if (declared.isEmpty() || declared.get() != SpecificationVersion.DRAFT_2020_12) {
      throw invalid(
          name + " must declare $schema " + SpecificationVersion.DRAFT_2020_12.getDialectId(),
          null);
    }
    try {
      Schema schema = registry.getSchema(node);
      schema.initializeValidators();
      return schema;
    } catch (RuntimeException e) {
      throw invalid(name + " failed to compile: " + e.getMessage(), e);
    }
  }

  private static TrustedConfigurationException invalid(String message, Throwable cause) {
    return new TrustedConfigurationException(
        TrustedConfigurationException.CONTRACT_SCHEMA_INVALID, "", message, cause);
  }
}
