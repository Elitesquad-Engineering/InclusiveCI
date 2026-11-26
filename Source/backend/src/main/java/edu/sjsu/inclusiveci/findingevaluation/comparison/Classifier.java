package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Classifies the findings of a compatible pair relative to BASE (Req 8.4, 10 to 13). Pure.
 *
 * <p>Per manifest state, using the coverage entries from {@link CoverageAnalyzer}:
 *
 * <ul>
 *   <li>Gap state (not comparable): {@code DECLARED} findings of both sides are grouped by fp1
 *       fingerprint into one {@code UNVERIFIED} entry per group with counts; each {@code UNMAPPED}
 *       finding gets its own {@code UNVERIFIED} entry with side, occurrence, and selector. Nothing in
 *       a gap state is ever {@code NEW}, {@code EXISTING}, {@code RESOLVED}, or {@code UNMAPPED}.
 *   <li>Comparable state: each {@code UNMAPPED} finding gets its own {@code UNMAPPED} entry and is
 *       never matched. {@code DECLARED} findings are grouped by fingerprint with counts b (BASE) and
 *       h (HEAD): (0,1) {@code NEW}, (1,1) {@code EXISTING}, (1,0) {@code RESOLVED}, b &gt; 1 or h
 *       &gt; 1 {@code AMBIGUOUS} for the whole group.
 * </ul>
 *
 * <p>Matching uses the fingerprint only; occurrence, selector, message, and impact never take part.
 * Impacts: {@code EXISTING} carries both impacts and {@link ImpactChange#of}, {@code NEW} the HEAD
 * impact, {@code RESOLVED} the BASE impact, other classes none. evidenceRefs are per side, sorted and
 * de-duplicated. The output is sorted by {@link #ORDER}, independent of input order.
 *
 * <p>Every finding must belong to a state with a coverage entry (validator invariant
 * FINDING_UNDECLARED_TARGET); otherwise {@link IllegalArgumentException} is thrown.
 */
final class Classifier {

  /**
   * Design sort key: componentId, stateId, findingType, ruleId or scenarioId, targetMapping,
   * stableTargetId, side, occurrence (absent first); then classification, fingerprint, and selector
   * as tie-breakers so the order is total.
   */
  static final Comparator<ClassifiedFinding> ORDER =
      Comparator.comparing(ClassifiedFinding::componentId)
          .thenComparing(ClassifiedFinding::stateId)
          .thenComparing(ClassifiedFinding::findingType)
          .thenComparing(Classifier::typeId, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(ClassifiedFinding::targetMapping)
          .thenComparing(
              ClassifiedFinding::stableTargetId, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(ClassifiedFinding::side, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(
              ClassifiedFinding::occurrence, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(ClassifiedFinding::classification)
          .thenComparing(
              ClassifiedFinding::fingerprint, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(
              ClassifiedFinding::selector, Comparator.nullsFirst(Comparator.naturalOrder()));

  private Classifier() {}

  static List<ClassifiedFinding> classify(
      List<CoverageEntry> coverage, ValidatedSideEvidence base, ValidatedSideEvidence head) {
    Objects.requireNonNull(coverage, "coverage");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");

    Map<StateKey, Boolean> comparable = new HashMap<>();
    for (CoverageEntry e : coverage) {
      comparable.put(new StateKey(e.componentId(), e.stateId()), e.comparable());
    }

    // State -> fingerprint -> group; TreeMap keeps grouping independent of input order.
    Map<StateKey, TreeMap<String, Group>> declared = new HashMap<>();
    List<ClassifiedFinding> out = new ArrayList<>();

    collect(Side.BASE, base.result().findings(), comparable, declared, out);
    collect(Side.HEAD, head.result().findings(), comparable, declared, out);

    for (Map.Entry<StateKey, TreeMap<String, Group>> state : declared.entrySet()) {
      boolean stateComparable = comparable.get(state.getKey());
      for (Map.Entry<String, Group> g : state.getValue().entrySet()) {
        out.add(groupEntry(g.getKey(), g.getValue(), stateComparable));
      }
    }

    out.sort(ORDER);
    return List.copyOf(out);
  }

  private static void collect(
      Side side,
      List<Finding> findings,
      Map<StateKey, Boolean> comparable,
      Map<StateKey, TreeMap<String, Group>> declared,
      List<ClassifiedFinding> out) {
    for (Finding f : findings) {
      StateKey key = new StateKey(f.componentId(), f.stateId());
      Boolean stateComparable = comparable.get(key);
      if (stateComparable == null) {
        throw new IllegalArgumentException(
            side + ": finding on a state without coverage " + f.componentId() + "/" + f.stateId());
      }
      if (f.targetMapping() == TargetMapping.UNMAPPED) {
        out.add(
            unmappedEntry(
                f, side, stateComparable ? Classification.UNMAPPED : Classification.UNVERIFIED));
      } else {
        String fp = Fingerprinter.fp1(f);
        Group group =
            declared.computeIfAbsent(key, k -> new TreeMap<>()).computeIfAbsent(fp, k -> new Group(f));
        group.add(side, f);
      }
    }
  }

  private static ClassifiedFinding unmappedEntry(Finding f, Side side, Classification c) {
    List<String> refs = sortedUnique(f.evidenceRefs());
    boolean isBase = side == Side.BASE;
    return new ClassifiedFinding(
        c,
        null,
        f.findingType(),
        f.componentId(),
        f.stateId(),
        f.ruleId(),
        f.scenarioId(),
        f.targetMapping(),
        null,
        side,
        f.occurrence(),
        f.selector(),
        isBase ? 1 : 0,
        isBase ? 0 : 1,
        null,
        null,
        null,
        isBase ? refs : List.of(),
        isBase ? List.of() : refs);
  }

  private static ClassifiedFinding groupEntry(String fp, Group g, boolean stateComparable) {
    int b = g.base.size();
    int h = g.head.size();
    Classification c;
    Impact baseImpact = null;
    Impact headImpact = null;
    ImpactChange change = null;
    if (!stateComparable) {
      c = Classification.UNVERIFIED;
    } else if (b > 1 || h > 1) {
      c = Classification.AMBIGUOUS;
    } else if (b == 0) {
      c = Classification.NEW;
      headImpact = g.head.get(0).impact();
    } else if (h == 0) {
      c = Classification.RESOLVED;
      baseImpact = g.base.get(0).impact();
    } else {
      c = Classification.EXISTING;
      baseImpact = g.base.get(0).impact();
      headImpact = g.head.get(0).impact();
      change = ImpactChange.of(baseImpact, headImpact);
    }
    Finding id = g.identity;
    return new ClassifiedFinding(
        c,
        fp,
        id.findingType(),
        id.componentId(),
        id.stateId(),
        id.ruleId(),
        id.scenarioId(),
        id.targetMapping(),
        id.stableTargetId(),
        null,
        null,
        null,
        b,
        h,
        baseImpact,
        headImpact,
        change,
        refsOf(g.base),
        refsOf(g.head));
  }

  private static List<String> refsOf(List<Finding> findings) {
    TreeSet<String> refs = new TreeSet<>();
    for (Finding f : findings) {
      refs.addAll(f.evidenceRefs());
    }
    return List.copyOf(refs);
  }

  private static List<String> sortedUnique(List<String> refs) {
    return List.copyOf(new TreeSet<>(refs));
  }

  private static String typeId(ClassifiedFinding f) {
    return f.findingType() == FindingType.AXE_RULE ? f.ruleId() : f.scenarioId();
  }

  private record StateKey(String componentId, String stateId) {}

  /** Findings sharing one fingerprint in one state. Identity fields are equal across members. */
  private static final class Group {
    final Finding identity;
    final List<Finding> base = new ArrayList<>();
    final List<Finding> head = new ArrayList<>();

    Group(Finding identity) {
      this.identity = identity;
    }

    void add(Side side, Finding f) {
      (side == Side.BASE ? base : head).add(f);
    }
  }
}
