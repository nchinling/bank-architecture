package sg.edu.rp.sandbox.account;

import java.math.BigDecimal;
import java.util.List;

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

import sg.edu.rp.sandbox.account.domain.Account;
import sg.edu.rp.sandbox.account.domain.AccountRepository;
import sg.edu.rp.sandbox.common.error.BusinessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Preservation test (bugfix design Property 2) for the <em>genuine</em>
 * payment-service outage path of the open-account dual-write.
 *
 * <p>This test is written observation-first against the UNFIXED account-service
 * code and must PASS on it, locking in the baseline that the fix must not change:
 * when the mirror write genuinely fails (non-2xx or transport error), the open
 * maps to {@code MIRROR_UNAVAILABLE} &rarr; HTTP 502 and the still-open local
 * transaction rolls back so no orphan account-service row is committed
 * (Req 3.6, 3.7).
 *
 * <p>The genuine failure is simulated through the {@link PaymentMirrorClient}
 * interface seam (how {@code OpenAccountService} depends on the mirror), with a
 * primary stub that throws exactly what {@code PaymentMirrorRestClient} throws on
 * a real non-2xx/transport failure. CUST-ALICE holds SAVINGS and CURRENT but not
 * INVESTMENT, so opening INVESTMENT passes all validation and reaches the mirror
 * write (the only path that exhibits the dual-write/rollback behaviour).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8080/realms/digital-bank"
})
class MirrorGenuineOutagePreservationTest {

    @TestConfiguration
    static class MockDecoderConfig {
        @Bean
        JwtDecoder jwtDecoder() {
            return mock(JwtDecoder.class);
        }

        /**
         * Simulates a genuine payment-service failure: this stub throws the same
         * {@code BusinessException("MIRROR_UNAVAILABLE", ...)} that
         * {@code PaymentMirrorRestClient} throws when the upstream call returns a
         * real non-2xx response or a transport error. Marked {@code @Primary} so it
         * replaces the real {@code PaymentMirrorRestClient} and the mirror is never
         * actually called over HTTP.
         */
        @Bean
        @Primary
        PaymentMirrorClient failingPaymentMirrorClient() {
            return new PaymentMirrorClient() {
                @Override
                public void createMirror(String accountNumber, String customerRef,
                                         String currency, BigDecimal balance) {
                    throw new BusinessException("MIRROR_UNAVAILABLE",
                            "The account could not be opened right now, please try again.");
                }

                @Override
                public void deleteMirror(String accountNumber) {
                    // no-op: a genuine create failure never commits a mirror row
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accountRepository;

    private static RequestPostProcessor asCustomer(String ref) {
        return jwt().jwt(j -> j.subject("sub-" + ref).claim("customer_ref", ref));
    }

    @Test
    void genuineMirrorFailureMapsTo502AndRollsBackWithNoOrphanRow() throws Exception {
        // Baseline: CUST-ALICE's seeded accounts (ACC-1001 SAVINGS, ACC-1002 CURRENT),
        // and no INVESTMENT account yet, so the open reaches the mirror write.
        List<Account> before = accountRepository.findByCustomerRef("CUST-ALICE");
        int countBefore = before.size();
        assertThat(before).noneMatch(a -> "INVESTMENT".equals(a.getAccountType()));
        // The number the generator would allocate first for a fresh open (ACC-3001).
        assertThat(accountRepository.existsByAccountNumber("ACC-3001")).isFalse();

        // A valid open that passes all validation and hits the (failing) mirror write.
        mockMvc.perform(post("/accounts")
                        .with(asCustomer("CUST-ALICE"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"INVESTMENT\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("MIRROR_UNAVAILABLE"));

        // Rollback: no orphan account-service row was committed.
        List<Account> after = accountRepository.findByCustomerRef("CUST-ALICE");
        assertThat(after).hasSize(countBefore);
        assertThat(after).noneMatch(a -> "INVESTMENT".equals(a.getAccountType()));
        assertThat(accountRepository.existsByAccountNumber("ACC-3001")).isFalse();
    }
}
