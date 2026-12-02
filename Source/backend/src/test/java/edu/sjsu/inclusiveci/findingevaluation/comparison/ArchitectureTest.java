package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * T-ARCH: source-level architecture rules for the pure comparison core (Req 1.2, 1.4, 1.5).
 *
 * <p>Allowed in the core on purpose: {@code java.security.MessageDigest} (Fingerprinter needs
 * sha256) and {@code java.util.regex}. Everything else listed in {@link #FORBIDDEN} is rejected.
 * Sources are located relative to the contracts directory system property that surefire already
 * provides ({@code ../backend/src/main/java}).
 */
class ArchitectureTest {

  private static final String BASE_PKG_PATH = "edu/sjsu/inclusiveci";
  private static final String CORE_PKG_PATH = BASE_PKG_PATH + "/findingevaluation/comparison";

  private static final Pattern FORBIDDEN =
      Pattern.compile(
          "\\b(com\\.fasterxml|com\\.networknt|java\\.io|java\\.nio|java\\.net|java\\.time"
              + "|java\\.util\\.Random|java\\.util\\.concurrent\\.ThreadLocalRandom"
              + "|java\\.security\\.SecureRandom|org\\.springframework|javax\\.sql|java\\.sql"
              + "|jakarta)\\b");
  private static final Pattern IMPORT =
      Pattern.compile("\\bimport\\s+(?:static\\s+)?([\\w.]+(?:\\.\\*)?)\\s*;");
  private static final Pattern BAD_COMPONENT =
      Pattern.compile("pass|fail|block|policy|verdict|gate|approve", Pattern.CASE_INSENSITIVE);

  private static Path mainJava() {
    String dir = System.getProperty("inclusiveci.contractsDir");
    assertTrue(dir != null && !dir.isBlank(), "inclusiveci.contractsDir must be set");
    return Path.of(dir).toAbsolutePath().normalize().resolve("../backend/src/main/java").normalize();
  }

  private static Path backendDir() {
    return mainJava().resolve("../../..").normalize();
  }

  private static String read(Path p) {
    try {
      return Files.readString(p, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(p.toString(), e);
    }
  }

  private static List<Path> javaFiles(Path root, boolean recursive) throws IOException {
    try (Stream<Path> s = recursive ? Files.walk(root) : Files.list(root)) {
      return s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
    }
  }

  /** Removes comments, string literals, text blocks and char literals, keeping code. */
  static String strip(String src) {
    StringBuilder out = new StringBuilder();
    int n = src.length();
    int i = 0;
    while (i < n) {
      char c = src.charAt(i);
      if (src.startsWith("//", i)) {
        while (i < n && src.charAt(i) != '\n') i++;
      } else if (src.startsWith("/*", i)) {
        int end = src.indexOf("*/", i + 2);
        i = end < 0 ? n : end + 2;
        out.append(' ');
      } else if (src.startsWith("\"\"\"", i)) {
        int end = src.indexOf("\"\"\"", i + 3);
        i = end < 0 ? n : end + 3;
        out.append("\"\"");
      } else if (c == '"' || c == '\'') {
        i++;
        while (i < n && src.charAt(i) != c) {
          if (src.charAt(i) == '\\') i++;
          i++;
        }
        i++;
        out.append(c).append(c);
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }

  /** Returns the forbidden references (imports and fully-qualified usages) found in the source. */
  static List<String> violations(String src) {
    String code = strip(src);
    List<String> found = new ArrayList<>();
    Matcher m = FORBIDDEN.matcher(code);
    while (m.find()) found.add(m.group());
    return found;
  }

  @Test
  void coreSourcesUseNoForbiddenImportsOrQualifiedNames() throws IOException {
    Path core = mainJava().resolve(CORE_PKG_PATH);
    assertTrue(Files.isDirectory(core), "core directory missing: " + core);
    List<Path> files = javaFiles(core, false);
    assertTrue(files.size() >= 40, "scan found only " + files.size() + " core files");
    List<String> problems = new ArrayList<>();
    for (Path f : files) {
      for (String v : violations(read(f))) {
        problems.add(f.getFileName() + ": " + v);
      }
    }
    assertTrue(problems.isEmpty(), "forbidden references in core: " + problems);
  }

  @Test
  void detectorFlagsForbiddenImportsAndQualifiedUsageButIgnoresComments() {
    String bad =
        "package p;\nimport java.io.File;\nimport static java.time.Instant.now;\n"
            + "import com.fasterxml.jackson.databind.*;\n"
            + "class A { java.net.URI u; Object o = java.nio.file.Path.of(\"x\"); }\n";
    List<String> v = violations(bad);
    assertTrue(v.containsAll(List.of("java.io", "java.time", "com.fasterxml", "java.net", "java.nio")), v.toString());

    String clean =
        "// import java.io.File;\n/* java.time.Instant */\n"
            + "class B { String s = \"java.net.URI\"; String t = \"\"\"\n java.io.File\n\"\"\"; char c = '\"'; }\n"
            + "import java.security.MessageDigest;\nimport java.util.regex.Pattern;\n";
    assertEquals(List.of(), violations(clean));
    assertTrue(IMPORT.matcher("import static a.b.C.*;").find());
  }

  @Test
  void resultTypesHaveNoDecisionComponents() {
    for (Class<?> c :
        List.of(ComparisonResult.class, ClassifiedFinding.class, CoverageEntry.class, Problem.class)) {
      assertTrue(c.isRecord(), c.getSimpleName() + " should be a record");
      for (RecordComponent rc : c.getRecordComponents()) {
        assertFalse(
            BAD_COMPONENT.matcher(rc.getName()).find(),
            c.getSimpleName() + " has decision-like component " + rc.getName());
      }
    }
  }

  @Test
  void noCommonOrUtilPackagesOrHelperClasses() throws IOException {
    Path base = mainJava().resolve(BASE_PKG_PATH);
    assertTrue(Files.isDirectory(base));
    try (Stream<Path> s = Files.walk(base)) {
      List<String> bad =
          s.filter(Files::isDirectory)
              .map(p -> p.getFileName().toString())
              .filter(n -> n.equals("common") || n.equals("util"))
              .toList();
      assertTrue(bad.isEmpty(), "forbidden package names: " + bad);
    }
    Path core = mainJava().resolve(CORE_PKG_PATH);
    for (Path f : javaFiles(core, false)) {
      String name = f.getFileName().toString().replace(".java", "");
      assertFalse(name.matches(".*(Util|Utils|Helper)$"), "helper-style class: " + name);
    }
  }

  @Test
  void noSpringPersistenceOrBannedBuildDependencies() throws IOException {
    // Durable-integration Req 1.3/1.4: Spring is allowed in the application modules, but the whole
    // findingevaluation tree (comparison, policy and their json adapters) stays Spring/JDBC-free.
    List<Path> all = javaFiles(mainJava().resolve(BASE_PKG_PATH + "/findingevaluation"), true);
    assertTrue(all.size() >= 50, "scan found only " + all.size() + " main files");
    Pattern banned =
        Pattern.compile("\\b(org\\.springframework|java\\.sql|javax\\.sql|jakarta)\\b");
    List<String> problems = new ArrayList<>();
    for (Path f : all) {
      Matcher m = banned.matcher(strip(read(f)));
      while (m.find()) problems.add(f.getFileName() + ": " + m.group());
    }
    assertTrue(problems.isEmpty(), problems.toString());

    String pom = read(backendDir().resolve("pom.xml"));
    Matcher a = Pattern.compile("<artifactId>([^<]*)</artifactId>").matcher(pom);
    int seen = 0;
    while (a.find()) {
      seen++;
      String id = a.group(1).toLowerCase();
      assertFalse(
          id.matches(".*(hibernate|jpa|jqwik|redis|kafka).*"), "banned artifactId: " + id);
    }
    assertTrue(seen > 0, "no artifactIds found in pom.xml");
  }

  // ---- PT18: policy core (Req 1.3, 1.4, 9.2) ----

  private static final String POLICY_PKG_PATH = BASE_PKG_PATH + "/findingevaluation/policy";
  private static final List<String> EXPECTED_POLICY_FILES =
      List.of(
          "PolicyEvaluator.java",
          "PolicySnapshot.java",
          "PolicyDecision.java",
          "PolicyReason.java",
          "PolicyOutcome.java",
          "ReasonSeverity.java",
          "ReasonCode.java",
          "CheckPresenter.java",
          "CheckPresentation.java");
  private static final Pattern COMPARISON_JSON_REF =
      Pattern.compile("\\bedu\\.sjsu\\.inclusiveci\\.findingevaluation\\.comparison\\.json\\b");
  private static final Pattern POLICY_REF =
      Pattern.compile("\\bedu\\.sjsu\\.inclusiveci\\.findingevaluation\\.policy\\b");

  /** Policy core files (directly in policy/, excluding policy/json/), failing closed if absent. */
  private static List<Path> policyCoreFiles() throws IOException {
    Path policy = mainJava().resolve(POLICY_PKG_PATH);
    assertTrue(Files.isDirectory(policy), "policy core directory missing: " + policy);
    List<Path> files = javaFiles(policy, false);
    assertTrue(files.size() >= 9, "scan found only " + files.size() + " policy core files");
    List<String> names = files.stream().map(p -> p.getFileName().toString()).toList();
    assertTrue(names.containsAll(EXPECTED_POLICY_FILES), "policy core files missing: " + names);
    return files;
  }

  @Test
  void policyCoreUsesNoForbiddenImportsOrQualifiedNames() throws IOException {
    List<String> problems = new ArrayList<>();
    for (Path f : policyCoreFiles()) {
      for (String v : violations(read(f))) {
        problems.add(f.getFileName() + ": " + v);
      }
    }
    assertTrue(problems.isEmpty(), "forbidden references in policy core: " + problems);
  }

  @Test
  void policyCoreDoesNotDependOnComparisonJson() throws IOException {
    List<String> problems = new ArrayList<>();
    for (Path f : policyCoreFiles()) {
      Matcher m = COMPARISON_JSON_REF.matcher(strip(read(f)));
      while (m.find()) problems.add(f.getFileName() + ": " + m.group());
    }
    assertTrue(problems.isEmpty(), "policy core references comparison.json: " + problems);
    assertTrue(COMPARISON_JSON_REF.matcher("import edu.sjsu.inclusiveci.findingevaluation.comparison.json.StrictJson;").find());
    assertFalse(COMPARISON_JSON_REF.matcher("import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;").find());
  }

  @Test
  void comparisonPackagesDoNotDependOnPolicy() throws IOException {
    Path core = mainJava().resolve(CORE_PKG_PATH);
    Path json = core.resolve("json");
    assertTrue(Files.isDirectory(json), "comparison json directory missing: " + json);
    List<Path> coreFiles = javaFiles(core, false);
    List<Path> jsonFiles = javaFiles(json, false);
    assertTrue(coreFiles.size() >= 40, "scan found only " + coreFiles.size() + " core files");
    assertTrue(jsonFiles.size() >= 10, "scan found only " + jsonFiles.size() + " json files");
    List<String> problems = new ArrayList<>();
    for (Path f : Stream.concat(coreFiles.stream(), jsonFiles.stream()).toList()) {
      Matcher m = POLICY_REF.matcher(strip(read(f)));
      while (m.find()) problems.add(f.getFileName() + ": " + m.group());
    }
    assertTrue(problems.isEmpty(), "comparison references policy: " + problems);
    assertTrue(POLICY_REF.matcher("import edu.sjsu.inclusiveci.findingevaluation.policy.*;").find());
    assertTrue(POLICY_REF.matcher("x = edu.sjsu.inclusiveci.findingevaluation.policy.json.W.f();").find());
  }

  @Test
  void mainWideScanIncludesPolicyJson() throws IOException {
    Path policyJson = mainJava().resolve(POLICY_PKG_PATH + "/json");
    assertTrue(Files.isDirectory(policyJson), "policy json directory missing: " + policyJson);
    List<Path> all = javaFiles(mainJava(), true);
    List<Path> jsonFiles = javaFiles(policyJson, false);
    assertFalse(jsonFiles.isEmpty(), "no policy json files found");
    assertTrue(all.containsAll(jsonFiles), "main-wide scan misses policy json files");
  }

  @Test
  void policyCoreHasNoHelperClasses() throws IOException {
    for (Path f : policyCoreFiles()) {
      String name = f.getFileName().toString().replace(".java", "");
      assertFalse(name.matches(".*(Util|Utils|Helper)$"), "helper-style class: " + name);
    }
  }

  @Test
  void onlyEvidenceValidatorConstructsValidatedSideEvidence() throws IOException {
    List<String> users = new ArrayList<>();
    for (Path f : javaFiles(mainJava(), true)) {
      if (strip(read(f)).contains("new ValidatedSideEvidence(")) {
        users.add(f.getFileName().toString());
      }
    }
    assertEquals(List.of("EvidenceValidator.java"), users);
    Constructor<?>[] ctors = ValidatedSideEvidence.class.getDeclaredConstructors();
    assertTrue(ctors.length > 0);
    for (Constructor<?> c : ctors) {
      assertFalse(Modifier.isPublic(c.getModifiers()), "public constructor: " + c);
    }
  }
}
