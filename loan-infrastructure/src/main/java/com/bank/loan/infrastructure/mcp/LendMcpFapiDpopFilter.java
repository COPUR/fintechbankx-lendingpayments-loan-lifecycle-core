package com.bank.loan.infrastructure.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces UUID X-FAPI-Interaction-ID, cryptographic JWT (RS256/ES256), and RFC 9449 DPoP proof
 * on /api/v1/lend/mcp/** endpoints.
 */
public class LendMcpFapiDpopFilter extends OncePerRequestFilter {

    public static final String INTERACTION_ID_HEADER = "X-FAPI-Interaction-ID";
    public static final String DPOP_HEADER = "DPoP";

    private final LendMcpJwtAndDpopVerifier verifier;
    private final ObjectMapper objectMapper;

    public LendMcpFapiDpopFilter(LendMcpJwtAndDpopVerifier verifier, ObjectMapper objectMapper) {
        this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/api/v1/lend/mcp");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String interactionId = request.getHeader(INTERACTION_ID_HEADER);
        if (!isValidUuid(interactionId)) {
            writeProblem(
                    request,
                    response,
                    HttpStatus.BAD_REQUEST,
                    "INVALID_FAPI_INTERACTION_ID",
                    "X-FAPI-Interaction-ID header must be a valid UUID");
            return;
        }
        response.setHeader(INTERACTION_ID_HEADER, interactionId.trim());

        try {
            LendMcpJwtAndDpopVerifier.VerifiedCaller caller = verifier.verify(
                    request,
                    request.getHeader(HttpHeaders.AUTHORIZATION),
                    request.getHeader(DPOP_HEADER));
            List<SimpleGrantedAuthority> authorities = caller.roles().stream()
                    .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                    .map(SimpleGrantedAuthority::new)
                    .toList();
            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    caller.subject(),
                    null,
                    authorities);
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request, response);
        } catch (AuthenticationException ex) {
            SecurityContextHolder.clearContext();
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "DPoP algs=\"ES256 RS256\"");
            writeProblem(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "UNAUTHORIZED",
                    ex.getMessage());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    public void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpStatus status,
            String code,
            String detail) throws IOException {
        LendProblemResponse body = new LendProblemResponse(
                "https://errors.fintechbankx.internal/lend/mcp/" + code.toLowerCase().replace('_', '-'),
                code,
                status.value(),
                code,
                detail,
                request.getRequestURI(),
                null);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private static boolean isValidUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            UUID.fromString(raw.trim());
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
