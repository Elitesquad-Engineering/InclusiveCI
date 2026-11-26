package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Strict JSON parsing for every document the adapter reads (Req 3.11).
 *
 * <ul>
 *   <li>Bytes must be valid UTF-8 (malformed or unmappable sequences are rejected, never replaced).
 *       Jackson's own UTF-16/UTF-32 auto-detection is bypassed because parsing starts from the
 *       strictly decoded string.
 *   <li>A leading byte order mark is rejected (RFC 8259 section 8.1 forbids emitting one).
 *   <li>Duplicate object keys are rejected ({@link StreamReadFeature#STRICT_DUPLICATE_DETECTION}).
 *   <li>Content after the first value is rejected ({@link
 *       DeserializationFeature#FAIL_ON_TRAILING_TOKENS}).
 *   <li>Empty or whitespace-only input is rejected.
 *   <li>Numbers with a fraction or exponent are parsed exactly as {@link java.math.BigDecimal}
 *       ({@link DeserializationFeature#USE_BIG_DECIMAL_FOR_FLOATS}); no value passes through {@code
 *       double}. Integer literals stay int, long, or BigInteger nodes (Jackson default). See {@link
 *       JsonIntegers} for how integer fields accept integral values such as {@code 1.0}, and {@link
 *       IntegerNormalization} for the step that turns them into exact integer nodes before schema
 *       conformance.
 *   <li>Resource limits, all far above real documents, reject oversized input before or during
 *       parsing (see the constants).
 * </ul>
 *
 * Jackson's defaults already reject comments, single quotes, unquoted names, NaN, and leading zeros.
 */
public final class StrictJson {

  /**
   * Maximum document size in bytes: 4 MiB. Real canonical scan results are about 5 to 7 KB,
   * provenance about 5 KB, the manifest 9 KB, and the largest contract schema 18 KB.
   */
  public static final int MAX_DOCUMENT_BYTES = 4 * 1024 * 1024;

  /**
   * Maximum characters in one number literal: 64. The longest legitimate integer is a long (19
   * digits plus sign); 64 leaves room for forms such as {@code 9007199254740993.000}.
   */
  public static final int MAX_NUMBER_LENGTH = 64;

  /** Maximum nesting depth: 64. Real documents nest at most 10 levels (scan result schema). */
  public static final int MAX_NESTING_DEPTH = 64;

  /** Maximum characters in one string value: 64 Ki. The longest real string is under 800. */
  public static final int MAX_STRING_LENGTH = 64 * 1024;

  /** Maximum characters in one property name: 1024. Real names are under 40. */
  public static final int MAX_NAME_LENGTH = 1024;

  private static final StreamReadConstraints CONSTRAINTS =
      StreamReadConstraints.builder()
          .maxDocumentLength(MAX_DOCUMENT_BYTES)
          .maxNumberLength(MAX_NUMBER_LENGTH)
          .maxNestingDepth(MAX_NESTING_DEPTH)
          .maxStringLength(MAX_STRING_LENGTH)
          .maxNameLength(MAX_NAME_LENGTH)
          .build();

  private static final ObjectMapper MAPPER =
      new ObjectMapper(
              JsonFactory.builder()
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .streamReadConstraints(CONSTRAINTS)
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  private StrictJson() {}

  /**
   * Parses one strict JSON document.
   *
   * @throws UnparsableJsonException if the bytes are not one strict UTF-8 JSON document within the
   *     resource limits
   */
  public static JsonNode parse(byte[] bytes) {
    Objects.requireNonNull(bytes, "bytes");
    if (bytes.length > MAX_DOCUMENT_BYTES) {
      throw new UnparsableJsonException("document exceeds " + MAX_DOCUMENT_BYTES + " bytes");
    }
    String text = decodeUtf8(bytes);
    if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
      throw new UnparsableJsonException("byte order mark is not allowed");
    }
    JsonNode node;
    try {
      node = MAPPER.readTree(text);
    } catch (JsonProcessingException e) {
      // Only the location-free summary; never echo document content.
      throw new UnparsableJsonException("invalid JSON: " + e.getOriginalMessage(), e);
    }
    if (node == null || node.isMissingNode()) {
      throw new UnparsableJsonException("no JSON content");
    }
    return node;
  }

  private static String decodeUtf8(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      throw new UnparsableJsonException("not valid UTF-8", e);
    }
  }
}
