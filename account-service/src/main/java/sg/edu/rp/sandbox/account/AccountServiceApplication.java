package sg.edu.rp.sandbox.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import sg.edu.rp.sandbox.account.config.ProductProperties;
import sg.edu.rp.sandbox.security.ResourceServerSecurityConfig;

/**
 * Account Service - accounts and balances.
 *
 * <p>Imports the shared resource-server security so accounts are protected and
 * scoped to the authenticated customer. {@code @EnableScheduling} drives the
 * {@code AccountOutboxPoller} that projects completed transfers onto balances.
 * {@code @EnableConfigurationProperties(ProductProperties.class)} binds the
 * {@code products.*} keys that drive the catalogue, Treasures eligibility and
 * card issuance.
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(ProductProperties.class)
@Import(ResourceServerSecurityConfig.class)
public class AccountServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(AccountServiceApplication.class, args);
    }
}
