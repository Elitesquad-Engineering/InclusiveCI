package edu.sjsu.inclusiveci.scanorchestration;

import java.util.Optional;

/** The side of a comparison an upload belongs to; stored as its name in {@code side_upload.side}. */
enum Side {
  BASE,
  HEAD;

  Side other() {
    return this == BASE ? HEAD : BASE;
  }

  /** Exactly {@code BASE} or {@code HEAD}; anything else is empty. */
  static Optional<Side> parse(String value) {
    if ("BASE".equals(value)) return Optional.of(BASE);
    if ("HEAD".equals(value)) return Optional.of(HEAD);
    return Optional.empty();
  }
}
