package com.bank.loan.infrastructure.wallet;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class WalletSecurityConfig {

    @Bean
    public WalletAccessTokenVerifier walletAccessTokenVerifier(
            ObjectProvider<RSAPublicKey> rsaPublicKeyProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        ObjectMapper mapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        return new JwtWalletAccessTokenVerifier(rsaPublicKeyProvider.getIfAvailable(), mapper);
    }

    @Bean
    public AuthenticationEntryPoint walletAuthenticationEntryPoint(
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        ObjectMapper mapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        return (request, response, authException) -> writeProblem(
                request,
                response,
                mapper,
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                authException.getMessage());
    }

    @Bean
    public AccessDeniedHandler walletAccessDeniedHandler(
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        ObjectMapper mapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        return (request, response, accessDeniedException) -> writeProblem(
                request,
                response,
                mapper,
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                accessDeniedException.getMessage());
    }

    @Bean
    public WalletFapiDpopFilter walletFapiDpopFilter(
            WalletAccessTokenVerifier tokenVerifier,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<Clock> clockProvider,
            AuthenticationEntryPoint walletAuthenticationEntryPoint) {
        return new WalletFapiDpopFilter(
                tokenVerifier,
                objectMapperProvider.getIfAvailable(ObjectMapper::new),
                clockProvider.getIfAvailable(Clock::systemUTC),
                walletAuthenticationEntryPoint);
    }

    @Bean
    public SecurityFilterChain walletSecurityFilterChain(
            HttpSecurity http,
            WalletFapiDpopFilter walletFapiDpopFilter,
            AuthenticationEntryPoint walletAuthenticationEntryPoint,
            AccessDeniedHandler walletAccessDeniedHandler) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/wallets/**",
                                "/api/v1/cashback/**",
                                "/api/v1/virtual-cards/**",
                                "/api/v1/pos-payments/**")
                        .authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(walletAuthenticationEntryPoint)
                        .accessDeniedHandler(walletAccessDeniedHandler))
                .addFilterBefore(walletFapiDpopFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            ObjectMapper mapper,
            HttpStatus status,
            String code,
            String detail) throws IOException {
        String interactionId = request.getHeader("X-FAPI-Interaction-ID");
        if (interactionId != null && !interactionId.isBlank()) {
            response.setHeader("X-FAPI-Interaction-ID", interactionId);
        } else {
            interactionId = null;
        }
        String traceparent = request.getHeader("traceparent");
        if (traceparent != null && !traceparent.isBlank()) {
            response.setHeader("traceparent", traceparent);
        } else {
            traceparent = null;
        }
        WalletSecurityProblem problem = new WalletSecurityProblem(
                "about:blank",
                code,
                status.value(),
                detail,
                code,
                interactionId,
                traceparent);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), problem);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record WalletSecurityProblem(
            String type,
            String title,
            int status,
            String detail,
            String code,
            String interactionId,
            String traceparent
    ) {}
}
