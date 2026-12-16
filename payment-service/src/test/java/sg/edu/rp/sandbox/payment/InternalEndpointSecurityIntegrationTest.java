package sg.edu.rp.sandbox.payment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bug-condition exploration + preservation guard for payment-service
 * {@code /internal/**} security (spec: internal-mirror-auth-502-fix).
 *
 * <p>account-service's {@code PaymentMirrorRestClient} calls
 * {@code POST /internal/accounts} with <strong>no</strong> bearer token. On the
 * UNFIXED code payment-service applies the shared
 * {@code ResourceServerSecurityConfig} ({@code .anyRequest().authenticated()}),
 * so the token-less service-to-service call is rejected with {@code 401} before
 * {@link sg.edu.rp.sandbox.payment.api.InternalAccountController} is reached;
 * the mirror client surfaces that as {@code 502 MIRROR_UNAVAILABLE}.
 *
 * <p>The tests here drive {@code /internal/**} with MockMvc and NO
 * authentication (no {@code .with(jwt())}):
 * <ul>
 *   <li><b>Case 1</b> {@link #createReachableWithoutToken()} — expects {@code 2xx};
 *       on UNFIXED code this FAILS with {@code 401} (the counterexample that
 *       confirms the auth gap).</li>
 *   <li><b>Case 2</b> {@link #deleteReachableWithoutToken()} — expects {@code 204};
 *       on UNFIXED code this FAILS with {@code 401}.</li>
 *   <li><b>Case 3</b> {@link #nonInternalPathStillRequiresToken()} — a
 *       preservation/guard case: a non-{@code /internal} path
 *       ({@code POST /payments/transfers}) with NO bearer still expects
 *       {@code 401}. PASSES on UNFIXED code and must keep passing after the fix,
 *       protecting against over-permitting beyond {@code /internal/**}.</li>
 * </ul>
 *
 * <p>Follows the existing repo style (see {@code PaymentTransferIntegrationTest}):
 * {@code @SpringBootTest} + {@code @AutoConfigureMockMvc} + {@code MockMvc}, a
 * {@code @TestConfiguration} providing a mock {@link JwtDecoder}, and a
 * {@code @TestPropertySource} setting the resource-server issuer-uri.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8080/realms/digital-bank"
})
class InternalEndpointSecurityIntegrationTest {

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtDecoder jwtDecoder() {
            return mock(JwtDecoder.class);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    /**
     * Case 1 — Create reachable without token.
     *
     * <p>{@code POST /internal/accounts} with a valid body and NO bearer should
     * be accepted by payment-service as a trusted internal call ({@code 200} for
     * an idempotent repeat, {@code 201} for a fresh create).
     *
     * <p><b>UNFIXED code:</b> FAILS with {@code 401} because {@code /internal/**}
     * falls under the shared {@code .anyRequest().authenticated()} chain.
     */
    @Test
    void createReachableWithoutToken() throws Exception {
        String body = """
            {"accountNumber":"ACC-EXPLORE-1","customerRef":"CUST-EXPLORE","currency":"SGD","balance":0.00}
            """;
        mockMvc.perform(post("/internal/accounts")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is2xxSuccessful());
    }

    /**
     * Case 2 — Delete reachable without token.
     *
     * <p>{@code DELETE /internal/accounts/{n}} with NO bearer should be accepted
     * as a trusted internal (idempotent compensating) call and return
     * {@code 204 No Content}.
     *
     * <p><b>UNFIXED code:</b> FAILS with {@code 401} for the same reason as case 1.
     */
    @Test
    void deleteReachableWithoutToken() throws Exception {
        mockMvc.perform(delete("/internal/accounts/{accountNumber}", "ACC-EXPLORE-1"))
                .andExpect(status().isNoContent());
    }

    /**
     * Case 3 — Over-permit guard: non-{@code /internal} path still requires a token.
     *
     * <p>{@code POST /payments/transfers} is a real, externally-facing
     * payment-service endpoint governed by the shared
     * {@code ResourceServerSecurityConfig} chain. Called with NO bearer token it
     * MUST be rejected with {@code 401}.
     *
     * <p>This is a preservation/guard case (design Property 2): it PASSES on the
     * UNFIXED code and must keep passing after the fix. If the {@code /internal/**}
     * fix were to accidentally over-permit beyond its scope, this case would flip
     * to a {@code 2xx}/{@code 4xx} other than {@code 401} and fail.
     */
    @Test
    void nonInternalPathStillRequiresToken() throws Exception {
        String body = """
            {"fromAccount":"ACC-1","toAccount":"ACC-2","amount":100.00,"description":"guard"}
            """;
        mockMvc.perform(post("/payments/transfers")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
    }
}
