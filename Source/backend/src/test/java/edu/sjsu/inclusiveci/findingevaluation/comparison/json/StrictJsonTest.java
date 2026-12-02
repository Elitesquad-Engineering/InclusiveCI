package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Strict parsing (Req 3.11): duplicate keys, trailing tokens, non-UTF-8, BOM, empty input. */
class StrictJsonTest {

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void parsesStrictDocument() {
    assertEquals("é", StrictJson.parse(utf8("{\"a\":[1,{\"b\":\"é\"}]}")).at("/a/1/b").asText());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"a\":1,\"a\":2}",
        "{\"o\":{\"k\":1,\"k\":1}}",
        "[{\"x\":true,\"y\":0,\"x\":false}]",
        "{\"a\":1} {\"b\":2}",
        "{\"a\":1}]",
        "{\"a\":1} x",
        "",
        "   ",
        "{\"a\":1,}",
        "{'a':1}",
        "{\"a\":NaN}",
        "{\"a\":1} // c",
        "{\"a\":01}"
      })
  void rejectsNonStrictText(String text) {
    assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(utf8(text)));
  }

  @Test
  void rejectsMalformedUtf8() {
    byte[] bytes = {'{', '"', 'a', '"', ':', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
    assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(bytes));
  }

  @Test
  void rejectsUtf16() {
    byte[] bytes = "{\"a\":1}".getBytes(StandardCharsets.UTF_16LE);
    assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(bytes));
  }

  @Test
  void rejectsByteOrderMark() {
    byte[] body = utf8("{\"a\":1}");
    byte[] bytes = new byte[body.length + 3];
    bytes[0] = (byte) 0xEF;
    bytes[1] = (byte) 0xBB;
    bytes[2] = (byte) 0xBF;
    System.arraycopy(body, 0, bytes, 3, body.length);
    assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(bytes));
  }
}
