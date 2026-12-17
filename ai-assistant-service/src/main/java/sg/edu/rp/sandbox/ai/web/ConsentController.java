package sg.edu.rp.sandbox.ai.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import sg.edu.rp.sandbox.ai.consent.ConsentService;

/**
 * User-facing consent endpoints under {@code /ai/consent} (served as
 * {@code /api/v1/ai/consent} via the gateway). This service is the trusted broker
 * between the browser and SAFR's admin surface (Requirement 7.1): the browser never
 * calls SAFR directly.
 *
 * <p><strong>Identity.</strong> Every operation derives the user strictly from the
 * verified JWT subject ({@code jwt.getSubject()}) and never from a request body, so a
 * user can only ever consent / revoke / query <em>for themselves</em> (Requirements
 * 2.1, 3.2, 4.1). A missing/invalid JWT is normally rejected by the resource-server
 * filter with 401; as defence in depth a {@code null} principal here also returns 401.
 *
 * <p><strong>Fail-closed.</strong> When SAFR is unreachable or the agent is not
 * bootstrapped, {@link ConsentService} throws
 * {@link sg.edu.rp.sandbox.ai.safr.SafrAdminException}, which
 * {@link GlobalExceptionHandler} maps to HTTP 503 - no consent is recorded.
 */
@RestController
@RequestMapping("/ai/consent")
public class ConsentController {

    private final ConsentService consentService;

    public ConsentController(ConsentService consentService) {
        this.consentService = consentService;
    }

    /** Report whether the signed-in user has opted in (Requirement 2). */
    @Operation(summary = "Get the signed-in user's assistant consent status",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping
    public ResponseEntity<ConsentStatus> status(@AuthenticationPrincipal Jwt jwt) {
        if (jwt == null) {
            return ResponseEntity.status(401).build();
        }
        ConsentService.ConsentView view = consentService.status(jwt.getSubject());
        return ResponseEntity.ok(new ConsentStatus(view.consented(), view.expiresAt()));
    }

    /** Grant consent (opt-in) for the signed-in user; idempotent (Requirement 3). */
    @Operation(summary = "Grant assistant consent for the signed-in user",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping
    public ResponseEntity<ConsentStatus> grant(@AuthenticationPrincipal Jwt jwt) {
        if (jwt == null) {
            return ResponseEntity.status(401).build();
        }
        String subject = jwt.getSubject();
        consentService.grant(subject);
        ConsentService.ConsentView view = consentService.status(subject);
        return ResponseEntity.ok(new ConsentStatus(true, view.expiresAt()));
    }

    /** Revoke the signed-in user's consent; idempotent, returns 204 (Requirement 4). */
    @Operation(summary = "Revoke assistant consent for the signed-in user",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @DeleteMapping
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt) {
        if (jwt == null) {
            return ResponseEntity.status(401).build();
        }
        consentService.revoke(jwt.getSubject());
        return ResponseEntity.noContent().build();
    }
}
