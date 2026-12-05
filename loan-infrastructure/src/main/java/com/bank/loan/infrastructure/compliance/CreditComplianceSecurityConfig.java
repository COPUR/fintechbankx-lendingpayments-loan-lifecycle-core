package com.bank.loan.infrastructure.compliance;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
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
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.Base64;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class CreditComplianceSecurityConfig {

    @Bean
    public FailClosedRsaJwtVerifier failClosedRsaJwtVerifier(
            ObjectProvider<RSAPublicKey> rsaPublicKeyProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            @Value("${credit.security.jwt.public-key-pem:}") String publicKeyPem
    ) {
        ObjectMapper mapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        RSAPublicKey key = rsaPublicKeyProvider.getIfAvailable();
        if (key == null && publicKeyPem != null && !publicKeyPem.isBlank()) {
            key = parseRsaPublicKeyPem(publicKeyPem);
        }
        return new FailClosedRsaJwtVerifier(key, mapper);
    }

    public static RSAPublicKey parseRsaPublicKeyPem(String pem) {
        try {
            String normalized = pem
                    .replace("\\n", "\n")
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] der = Base64.getDecoder().decode(normalized);
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid credit.security.jwt.public-key-pem configuration", ex);
        }
    }

    @Bean
    public AuthenticationEntryPoint creditAuthenticationEntryPoint(
            ObjectProvider<ObjectMapper> objectMapperProvider
    ) {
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
    public AccessDeniedHandler creditAccessDeniedHandler(
            ObjectProvider<ObjectMapper> objectMapperProvider
    ) {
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
    public CreditFapiDpopFilter creditFapiDpopFilter(
            FailClosedRsaJwtVerifier failClosedRsaJwtVerifier,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<Clock> clockProvider,
            AuthenticationEntryPoint creditAuthenticationEntryPoint
    ) {
        return new CreditFapiDpopFilter(
                failClosedRsaJwtVerifier,
                objectMapperProvider.getIfAvailable(ObjectMapper::new),
                clockProvider.getIfAvailable(Clock::systemUTC),
                creditAuthenticationEntryPoint);
    }

    @Bean
    @Order(1)
    public SecurityFilterChain creditComplianceSecurityFilterChain(
            HttpSecurity http,
            CreditFapiDpopFilter creditFapiDpopFilter,
            AuthenticationEntryPoint creditAuthenticationEntryPoint,
            AccessDeniedHandler creditAccessDeniedHandler
    ) throws Exception {
        return http
                .securityMatcher("/api/v1/credit-compliance/**", "/api/v1/underwriting/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(creditAuthenticationEntryPoint)
                        .accessDeniedHandler(creditAccessDeniedHandler))
                .addFilterBefore(creditFapiDpopFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            ObjectMapper mapper,
            HttpStatus status,
            String code,
            String detail
    ) throws IOException {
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
        CreditSecurityProblem problem = new CreditSecurityProblem(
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
    private record CreditSecurityProblem(
            String type,
            String title,
            int status,
            String detail,
            String code,
            String interactionId,
            String traceparent
    ) {}
}
