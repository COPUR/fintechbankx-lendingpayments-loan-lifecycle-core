package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.InsufficientCreditException;
import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.application.wallet.WalletNotFoundException;
import com.bank.loan.domain.mandate.HitlApprovalRequiredException;
import com.bank.loan.domain.mandate.MandateNotFoundException;
import com.bank.loan.domain.mandate.MandatePolicyViolationException;
import com.bank.loan.domain.wallet.InsufficientWalletFundingException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * RFC 9457 ProblemDetail advice scoped exclusively to LendMcpController,
 * also enforcing OpenAPI additionalProperties=false (FAIL_ON_UNKNOWN_PROPERTIES).
 */
@RestControllerAdvice(assignableTypes = LendMcpController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LendMcpProblemAdvice extends RequestBodyAdviceAdapter {

    private static final ObjectMapper STRICT_REQUEST_MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    @Override
    public boolean supports(
            MethodParameter methodParameter,
            Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) {
        return AbstractJackson2HttpMessageConverter.class.isAssignableFrom(converterType);
    }

    @Override
    public HttpInputMessage beforeBodyRead(
            HttpInputMessage inputMessage,
            MethodParameter parameter,
            Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] raw = inputMessage.getBody().readAllBytes();
        try {
            STRICT_REQUEST_MAPPER.readValue(raw, STRICT_REQUEST_MAPPER.constructType(targetType));
        } catch (JsonProcessingException ex) {
            throw new HttpMessageNotReadableException("Invalid JSON request payload: " + ex.getOriginalMessage(), ex, inputMessage);
        }
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(raw);
            }

            @Override
            public HttpHeaders getHeaders() {
                return inputMessage.getHeaders();
            }
        };
    }

    @ExceptionHandler({MandateNotFoundException.class, WalletNotFoundException.class})
    public ResponseEntity<LendProblemResponse> handleNotFound(
            RuntimeException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage(), request, null);
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<LendProblemResponse> handleConflict(
            IdempotencyConflictException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", ex.getMessage(), request, null);
    }

    @ExceptionHandler(MandatePolicyViolationException.class)
    public ResponseEntity<LendProblemResponse> handleMandateViolation(
            MandatePolicyViolationException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, ex.getDenialCode(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(MandateViolationException.class)
    public ResponseEntity<LendProblemResponse> handleWalletMandateViolation(
            MandateViolationException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, "MANDATE_VIOLATION", ex.getMessage(), request, null);
    }

    @ExceptionHandler(HitlApprovalRequiredException.class)
    public ResponseEntity<LendProblemResponse> handleHitlRequired(
            HitlApprovalRequiredException ex,
            HttpServletRequest request) {
        return problem(
                HttpStatus.FORBIDDEN,
                "HITL_APPROVAL_REQUIRED",
                ex.getMessage(),
                request,
                ex.getApprovalId());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<LendProblemResponse> handleAccessDenied(
            AccessDeniedException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", ex.getMessage(), request, null);
    }

    @ExceptionHandler(InsufficientCreditException.class)
    public ResponseEntity<LendProblemResponse> handleInsufficientCredit(
            InsufficientCreditException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_CREDIT", ex.getMessage(), request, null);
    }

    @ExceptionHandler({InsufficientWalletFundingException.class, IllegalStateException.class})
    public ResponseEntity<LendProblemResponse> handleDomainRuleViolation(
            RuntimeException ex,
            HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "DOMAIN_RULE_VIOLATION", ex.getMessage(), request, null);
    }

    @ExceptionHandler({
            IllegalArgumentException.class,
            MissingRequestHeaderException.class,
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<LendProblemResponse> handleBadRequest(
            Exception ex,
            HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", ex.getMessage(), request, null);
    }

    private static ResponseEntity<LendProblemResponse> problem(
            HttpStatus status,
            String code,
            String detail,
            HttpServletRequest request,
            UUID hitlApprovalId) {
        LendProblemResponse body = new LendProblemResponse(
                "https://errors.fintechbankx.internal/lend/mcp/" + code.toLowerCase().replace('_', '-'),
                code,
                status.value(),
                code,
                detail,
                request != null ? request.getRequestURI() : null,
                hitlApprovalId != null ? hitlApprovalId.toString() : null);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }
}
