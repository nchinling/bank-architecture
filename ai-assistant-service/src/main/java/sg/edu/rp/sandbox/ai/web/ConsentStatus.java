package sg.edu.rp.sandbox.ai.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Response body for {@code /ai/consent} (Requirement 2.2): whether the authenticated
 * user has opted in, plus an optional expiry. {@code expiresAt} is best-effort and is
 * omitted from the JSON when {@code null} ({@code @JsonInclude NON_NULL}), so the
 * minimum guaranteed shape is {@code { "consented": boolean }}.
 *
 * @param consented whether the user (JWT {@code sub}) has an active mandate for the agent
 * @param expiresAt when that consent expires, or {@code null}/omitted when unknown
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsentStatus(boolean consented, Instant expiresAt) {
}
