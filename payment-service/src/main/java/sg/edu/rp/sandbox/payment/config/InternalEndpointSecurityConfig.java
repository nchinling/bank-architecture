package sg.edu.rp.sandbox.payment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * payment-service-local security configuration for internal, service-to-service
 * endpoints.
 *
 * <p>Declares a dedicated {@link SecurityFilterChain} scoped to {@code /internal/**}
 * via {@link HttpSecurity#securityMatcher}. Because this bean runs at
 * {@link Ordered#HIGHEST_PRECEDENCE}, it is evaluated before the shared
 * {@code ResourceServerSecurityConfig} chain and governs internal paths only.
 *
 * <p>Internal endpoints are reachable only on the internal network (never routed
 * through the gateway), so this chain permits all requests with no JWT validation,
 * matching the stateless, CSRF-disabled posture of the shared chain. Every other
 * path falls through to the shared resource-server chain and still requires a
 * bearer token, unchanged.
 */
@Configuration
public class InternalEndpointSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain internalSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}
