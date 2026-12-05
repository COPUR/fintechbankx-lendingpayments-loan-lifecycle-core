package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.ComplianceResourceNotFoundException;
import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.domain.underwriting.UnderwritingConsentDeniedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = CreditComplianceController.class)
public class CreditComplianceProblemAdvice {

    @ExceptionHandler(ComplianceResourceNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(ComplianceResourceNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "COMPLIANCE_RESOURCE_NOT_FOUND", ex.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleConflict(IdempotencyConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", ex.getMessage());
    }

    @ExceptionHandler(MandateViolationException.class)
    public ResponseEntity<ProblemDetail> handleMandateViolation(MandateViolationException ex) {
        return problem(HttpStatus.FORBIDDEN, "MANDATE_VIOLATION", ex.getMessage());
    }

    @ExceptionHandler(UnderwritingConsentDeniedException.class)
    public ResponseEntity<ProblemDetail> handleConsentDenied(UnderwritingConsentDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "CONSENT_REQUIRED", ex.getMessage());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ProblemDetail> handleDomainRuleViolation(IllegalStateException ex) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "DOMAIN_RULE_VIOLATION", ex.getMessage());
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        MissingRequestHeaderException.class,
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<ProblemDetail> handleBadRequest(Exception ex) {
        String detail = ex instanceof MethodArgumentNotValidException manve
                ? "Request payload validation failed (" + manve.getErrorCount() + " errors)"
                : ex.getMessage();
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(code);
        problem.setProperty("code", code);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
