package edu.sjsu.inclusiveci.findingevaluation;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ContractSchemas;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ManifestJsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * The trusted manifest and contract schemas, read once from a trusted directory (normally {@code
 * Source/contracts}). Loading compiles both schemas and validates the manifest, so a broken trusted
 * configuration fails at startup instead of during an upload.
 */
public final class TrustedContracts {
  static final String MANIFEST_FILE = "target-manifest.json";
  static final String SCAN_RESULT_SCHEMA_FILE = "scan-result.schema.json";
  static final String MANIFEST_SCHEMA_FILE = "target-manifest.schema.json";

  private final byte[] manifestBytes;
  private final String manifestSha256;
  private final ContractSchemas schemas;

  private TrustedContracts(byte[] manifestBytes, ContractSchemas schemas) {
    this.manifestBytes = manifestBytes;
    this.manifestSha256 = sha256Hex(manifestBytes);
    this.schemas = schemas;
  }

  /**
   * Reads {@code target-manifest.json}, {@code scan-result.schema.json} and {@code
   * target-manifest.schema.json} from {@code contractsDir}.
   *
   * @throws UncheckedIOException if a file cannot be read
   * @throws IllegalStateException if a schema or the manifest is invalid
   */
  public static TrustedContracts load(Path contractsDir) {
    Objects.requireNonNull(contractsDir, "contractsDir");
    byte[] manifest = read(contractsDir.resolve(MANIFEST_FILE));
    byte[] scanSchema = read(contractsDir.resolve(SCAN_RESULT_SCHEMA_FILE));
    byte[] manifestSchema = read(contractsDir.resolve(MANIFEST_SCHEMA_FILE));
    try {
      ContractSchemas schemas = ContractSchemas.load(scanSchema, manifestSchema);
      ManifestJsonMapper.fromBytes(manifest, schemas);
      return new TrustedContracts(manifest, schemas);
    } catch (RuntimeException e) {
      throw new IllegalStateException("trusted contracts are invalid: " + e.getMessage(), e);
    }
  }

  /** Lowercase hex sha256 of the exact manifest bytes. */
  public String manifestSha256() {
    return manifestSha256;
  }

  byte[] manifestBytes() {
    return manifestBytes.clone();
  }

  ContractSchemas schemas() {
    return schemas;
  }

  private static byte[] read(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read trusted contract file " + file.getFileName(), e);
    }
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
