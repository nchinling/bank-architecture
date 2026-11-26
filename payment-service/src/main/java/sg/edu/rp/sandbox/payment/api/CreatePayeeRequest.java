package sg.edu.rp.sandbox.payment.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for saving a payee. The owning customer is taken from the
 * authenticated token, never from the request. Currency is optional and
 * defaults to SGD (the sandbox's single currency).
 */
public record CreatePayeeRequest(
        @NotBlank(message = "label is required")
        @Size(max = 100, message = "label must be at most 100 characters") String label,
        @NotBlank(message = "destinationAccount is required")
        @Size(max = 20, message = "destinationAccount must be at most 20 characters") String destinationAccount,
        @Size(max = 3, message = "currency must be a 3-letter code") String currency) {
}
