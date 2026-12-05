package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.cardqr.CardNotFoundException;
import com.bank.loan.application.cardqr.PosAcquirerException;
import com.bank.loan.application.cardqr.PosSettlementCompensatedException;
import com.bank.loan.application.cardqr.PosTransactionNotFoundException;
import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.application.wallet.WalletNotFoundException;
import com.bank.loan.domain.wallet.InsufficientWalletFundingException;
import com.bank.loan.infrastructure.cardqr.CardQrCashbackController;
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

@RestControllerAdvice(assignableTypes = {WalletController.class, CardQrCashbackController.class})
public class WalletProblemAdvice {

    @ExceptionHandler(WalletNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(WalletNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND", ex.getMessage());
    }

    @ExceptionHandler({CardNotFoundException.class, PosTransactionNotFoundException.class})
    public ResponseEntity<ProblemDetail> handleCardOrPosNotFound(RuntimeException ex) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage());
    }

    @ExceptionHandler(PosSettlementCompensatedException.class)
    public ResponseEntity<ProblemDetail> handleSettlementCompensated(PosSettlementCompensatedException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "POS_SETTLEMENT_COMPENSATED", ex.getMessage());
    }

    @ExceptionHandler(PosAcquirerException.class)
    public ResponseEntity<ProblemDetail> handlePosAcquirerError(PosAcquirerException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "POS_ACQUIRER_ERROR", ex.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleConflict(IdempotencyConflictException ex) {
        return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", ex.getMessage());
    }

    @ExceptionHandler(MandateViolationException.class)
    public ResponseEntity<ProblemDetail> handleMandateViolation(MandateViolationException ex) {
        return problem(HttpStatus.FORBIDDEN, "MANDATE_VIOLATION", ex.getMessage());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", ex.getMessage());
    }

    @ExceptionHandler({
        InsufficientWalletFundingException.class,
        IllegalStateException.class,
        ArithmeticException.class
    })
    public ResponseEntity<ProblemDetail> handleDomainRuleViolation(RuntimeException ex) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "DOMAIN_RULE_VIOLATION", ex.getMessage());
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        MissingRequestHeaderException.class,
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<ProblemDetail> handleBadRequest(Exception ex) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", ex.getMessage());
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
