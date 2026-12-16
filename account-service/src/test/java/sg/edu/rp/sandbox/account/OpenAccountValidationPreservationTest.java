package sg.edu.rp.sandbox.account;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import sg.edu.rp.sandbox.account.PaymentMirrorClient;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Preservation baseline (bugfix task 3.1, design Property 2) for the open-account
 * validation outcomes that short-circuit BEFORE the payment-service mirror write.
 *
 * <p>These outcomes do not satisfy the bug condition (they never reach
 * {@code createMirror(...)}), so they must behave identically before and after the
 * internal-mirror-auth-502 fix. This test observes and locks in the current
 * behaviour on the UNFIXED code:
 * <ul>
 *   <li>{@code DUPLICATE_PRODUCT} &rarr; 409,</li>
 *   <li>{@code UNKNOWN_PRODUCT} &rarr; 400,</li>
 *   <li>{@code NOT_ELIGIBLE} &rarr; 422,</li>
 *   <li>{@code NO_CUSTOMER_REF} &rarr; 403.</li>
 * </ul>
 *
 * <p>The {@link PaymentMirrorClient} interface seam is replaced with a Mockito mock
 * so (a) no live payment-service is required and (b) we can assert the mirror is
 * never touched for these short-circuit paths. Follows the repo style
 * ({@code AccountOwnershipIntegrationTest}): {@code @SpringBootTest} +
 * {@code @AutoConfigureMockMvc} + {@code MockMvc}, a {@code @TestConfiguration}
 * mock {@code JwtDecoder}, {@code @TestPropertySource} issuer-uri, and the
 * {@code jwt()} post-processor for authenticated calls.
 *
 * <p>Seeded data (V2): CUST-ALICE holds SAVINGS (ACC-1001, 5000.00) and CURRENT
 * (ACC-1002, 1200.50) — a 6200.50 SGD qualifying balance, which is below the
 * default Treasures eligibility threshold (100000.00), so a TREASURES open for
 * Alice is NOT_ELIGIBLE.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8080/realms/digital-bank"
})
class OpenAccountValidationPreservationTest {

    @TestConfiguration
    static class MockBeansConfig {
        @Bean
        JwtDecoder jwtDecoder() {
            return mock(JwtDecoder.class);
        }

        /**
         * Replace the real {@link PaymentMirrorRestClient} with a mock so these
         * short-circuit validation paths need no live payment-service, and so the
         * test can assert the mirror is never invoked.
         */
        @Bean
        @Primary
        PaymentMirrorClient paymentMirrorClient() {
            return mock(PaymentMirrorClient.class);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PaymentMirrorClient paymentMirrorClient;

    /** Authenticated caller with a customer_ref claim (owner resolved from token). */
    private static RequestPostProcessor asCustomer(String ref) {
        return jwt().jwt(j -> j.subject("sub-" + ref).claim("customer_ref", ref));
    }

    /** Authenticated caller whose token carries neither a customer_ref claim nor a subject. */
    private static RequestPostProcessor asCustomerWithoutRef() {
        return jwt().jwt(j -> j.subject(null).claim("scope", "openid"));
    }

    private static String body(String accountType) {
        return "{\"accountType\":\"" + accountType + "\"}";
    }

    @Test
    void duplicateProductReturns409AndDoesNotReachMirror() throws Exception {
        // CUST-ALICE already holds an open CURRENT account (ACC-1002).
        mockMvc.perform(post("/accounts")
                        .with(asCustomer("CUST-ALICE"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("CURRENT")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("DUPLICATE_PRODUCT"));

        verifyNoInteractions(paymentMirrorClient);
    }

    @Test
    void unknownProductReturns400AndDoesNotReachMirror() throws Exception {
        mockMvc.perform(post("/accounts")
                        .with(asCustomer("CUST-ALICE"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("GOLD")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("UNKNOWN_PRODUCT"));

        verifyNoInteractions(paymentMirrorClient);
    }

    @Test
    void notEligibleReturns422AndDoesNotReachMirror() throws Exception {
        // CUST-ALICE qualifying balance (6200.50) is below the Treasures threshold (100000.00).
        mockMvc.perform(post("/accounts")
                        .with(asCustomer("CUST-ALICE"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("TREASURES")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("NOT_ELIGIBLE"));

        verifyNoInteractions(paymentMirrorClient);
    }

    @Test
    void noCustomerRefReturns403AndDoesNotReachMirror() throws Exception {
        // Authenticated, but the token resolves to no customer reference.
        mockMvc.perform(post("/accounts")
                        .with(asCustomerWithoutRef())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("INVESTMENT")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("NO_CUSTOMER_REF"));

        verifyNoInteractions(paymentMirrorClient);
    }
}
