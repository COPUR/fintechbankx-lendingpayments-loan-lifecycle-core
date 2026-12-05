package com.bank.loan.infrastructure.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Fail-closed FAPI 2.0 security configuration for /api/v1/lend/mcp/** separated from Wave 1 WalletSecurityConfig.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class LendMcpSecurityConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain lendMcpSecurityFilterChain(
            HttpSecurity http,
            LendMcpJwtAndDpopVerifier verifier,
            ObjectProvider<ObjectMapper> objectMapperProvider) throws Exception {
        ObjectMapper mapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        LendMcpFapiDpopFilter filter = new LendMcpFapiDpopFilter(verifier, mapper);
        return http
                .securityMatcher("/api/v1/lend/mcp/**")
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) -> {
                            res.setHeader(HttpHeaders.WWW_AUTHENTICATE, "DPoP algs=\"ES256 RS256\"");
                            filter.writeProblem(
                                    req,
                                    res,
                                    HttpStatus.UNAUTHORIZED,
                                    "UNAUTHORIZED",
                                    authEx.getMessage());
                        })
                        .accessDeniedHandler((req, res, accessEx) ->
                                filter.writeProblem(
                                        req,
                                        res,
                                        HttpStatus.FORBIDDEN,
                                        "FORBIDDEN",
                                        accessEx.getMessage())))
                .addFilterBefore(filter, AuthorizationFilter.class)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(UserDetailsService.class)
    public UserDetailsService lendMcpDisabledUserDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("Interactive login disabled for LEND MCP");
        };
    }

    @Bean
    @ConditionalOnMissingBean(PlatformTransactionManager.class)
    public InMemoryLendTransactionManager inMemoryLendTransactionManager() {
        return new InMemoryLendTransactionManager();
    }

    public static class InMemoryLendTransactionManager extends AbstractPlatformTransactionManager {

        private final AtomicLong commitCount = new AtomicLong();
        private final AtomicLong rollbackCount = new AtomicLong();

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // No-op in-memory begin.
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commitCount.incrementAndGet();
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbackCount.incrementAndGet();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return false;
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            // No-op cleanup.
        }

        public long getCommitCount() {
            return commitCount.get();
        }

        public long getRollbackCount() {
            return rollbackCount.get();
        }
    }
}
