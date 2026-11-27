package edu.sjsu.inclusiveci.githubintegration;

import java.time.Duration;

/**
 * Typed result of one {@link GitHubClient} call (durable-integration Req 6.3). Outcomes carry only
 * an HTTP status, a check run ID or a fixed reason, never a response body, header or token, so
 * nothing secret or unbounded can reach the database, the audit table, exceptions or logs.
 */
sealed interface GitHubOutcome {

  /** Stable code stored in {@code last_error_code} and in the audit table. */
  String code();

  /** HTTP status for the audit table, or {@code null} when no response was received. */
  Integer httpStatus();

  /** 2xx; for a list call, the matching check run was found. */
  record Ok(long checkRunId) implements GitHubOutcome {
    public Ok {
      if (checkRunId < 1) throw new IllegalArgumentException("checkRunId: must be at least 1");
    }

    @Override
    public String code() {
      return "OK";
    }

    @Override
    public Integer httpStatus() {
      return null;
    }
  }

  /** A list call found no check run with the external ID. */
  record NotFound() implements GitHubOutcome {
    @Override
    public String code() {
      return "NOT_FOUND";
    }

    @Override
    public Integer httpStatus() {
      return null;
    }
  }

  /**
   * The request certainly had no effect and may be repeated later: 429, rate-limited 403, or a 5xx
   * or timeout of an idempotent request.
   *
   * @param status HTTP status, or 0 when no response was received
   * @param retryAfter the server's {@code Retry-After}, or {@code null}
   */
  record Retryable(int status, Duration retryAfter) implements GitHubOutcome {
    public Retryable {
      if (status != 0 && (status < 100 || status > 599)) {
        throw new IllegalArgumentException("status: must be 0 or an HTTP status");
      }
      if (retryAfter != null && retryAfter.isNegative()) {
        throw new IllegalArgumentException("retryAfter: must not be negative");
      }
    }

    static Retryable noResponse() {
      return new Retryable(0, null);
    }

    @Override
    public String code() {
      return status == 0 ? "NO_RESPONSE" : "HTTP_" + status;
    }

    @Override
    public Integer httpStatus() {
      return status == 0 ? null : status;
    }
  }

  /**
   * The request may or may not have taken effect (Req 5.4): a timeout or connection error after
   * the request was sent, or a 5xx response.
   *
   * @param reason why the effect is unknown
   * @param status HTTP status, or 0 when no response was received
   */
  record Ambiguous(Reason reason, int status) implements GitHubOutcome {
    /** Why a request's effect is unknown. */
    enum Reason {
      TIMEOUT,
      CONNECTION_ERROR,
      SERVER_ERROR,
      /** The client failed unexpectedly; the publisher cannot rule out that the request was sent. */
      CLIENT_FAILURE
    }

    public Ambiguous {
      if (reason == null) throw new IllegalArgumentException("reason: required");
      if (status != 0 && (status < 100 || status > 599)) {
        throw new IllegalArgumentException("status: must be 0 or an HTTP status");
      }
    }

    Ambiguous(Reason reason) {
      this(reason, 0);
    }

    @Override
    public String code() {
      return status == 0 ? reason.name() : "HTTP_" + status;
    }

    @Override
    public Integer httpStatus() {
      return status == 0 ? null : status;
    }
  }

  /** 401, 403 (not rate-limited), 404 or 422: repeating the request cannot help (Req 5.6). */
  record Permanent(int status) implements GitHubOutcome {
    public Permanent {
      if (status < 400 || status > 499) throw new IllegalArgumentException("status: must be a 4xx status");
    }

    @Override
    public String code() {
      return "HTTP_" + status;
    }

    @Override
    public Integer httpStatus() {
      return status;
    }
  }
}
