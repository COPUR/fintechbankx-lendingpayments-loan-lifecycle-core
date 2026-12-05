package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.LoanManagementService;
import com.bank.loan.application.dto.CreateLoanRequest;
import com.bank.loan.application.dto.LoanResponse;
import com.bank.loan.application.mcp.LendMcpCommandsAndViews;
import com.bank.loan.application.mcp.LendWalletLoanActionPort;
import com.bank.loan.application.wallet.CheckoutSplitTenderCommand;
import com.bank.loan.application.wallet.SplitTenderView;
import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletView;
import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendToolOperation;
import com.bank.loan.domain.mandate.MandatePolicyViolationException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Executes guarded in-family LEND Wallet Ledger and Loan Origination actions strictly inside Family 3.
 */
@Component
public class InFamilyWalletLoanActionAdapter implements LendWalletLoanActionPort {

    private static final BigDecimal DEFAULT_APR = new BigDecimal("0.18");
    private static final BigInteger MAX_LONG_MINOR = BigInteger.valueOf(Long.MAX_VALUE);

    private final WalletLedgerService walletLedgerService;
    private final LoanManagementService loanManagementService;

    public InFamilyWalletLoanActionAdapter(
            @Autowired(required = false) WalletLedgerService walletLedgerService,
            @Autowired(required = false) LoanManagementService loanManagementService) {
        this.walletLedgerService = walletLedgerService;
        this.loanManagementService = loanManagementService;
    }

    @Override
    public String executeInFamilyAction(
            LendAgentMandate mandate,
            LendToolOperation operation,
            LendMcpCommandsAndViews.ExecuteMcpToolRequest request,
            String idempotencyKey,
            String traceparent) {
        BigInteger minorAmount = new BigInteger(request.amountMinorUnits());
        if (minorAmount.signum() <= 0) {
            throw new IllegalArgumentException("amountMinorUnits must be positive");
        }
        String validTraceparent = com.bank.loan.application.mcp.LendMcpOutboxMessage
                .normalizeTraceparent(traceparent);
        String orderId = (request.referenceId() != null && !request.referenceId().isBlank())
                ? request.referenceId().trim()
                : "ord-" + UUID.randomUUID().toString().substring(0, 12);

        switch (operation) {
            case WALLET_TRANSFER, WALLET_SPLIT_CHECKOUT:
                if (request.walletId() == null || request.walletId().isBlank()) {
                    throw new IllegalArgumentException("walletId is required for " + operation);
                }
                if (walletLedgerService == null) {
                    throw new IllegalStateException("WalletLedgerService is required for " + operation);
                }
                if (minorAmount.compareTo(MAX_LONG_MINOR) > 0) {
                    throw new IllegalArgumentException("amountMinorUnits exceeds wallet minor-unit ledger range");
                }
                String normalizedWalletId = request.walletId().trim();
                WalletView wallet = walletLedgerService.getWallet(normalizedWalletId);
                if (!mandate.getCustomerRef().equals(wallet.customerRef())) {
                    throw new MandatePolicyViolationException(
                            "WALLET_OWNERSHIP_MISMATCH",
                            "Target wallet does not belong to mandate customerRef");
                }
                long minorLong = minorAmount.longValueExact();
                long cardFallback = operation == LendToolOperation.WALLET_SPLIT_CHECKOUT ? minorLong : 0L;
                SplitTenderView view = walletLedgerService.payAtCheckout(
                        normalizedWalletId,
                        new CheckoutSplitTenderCommand(
                                orderId,
                                minorLong,
                                request.currency(),
                                cardFallback,
                                0L),
                        "mcp-" + idempotencyKey.substring(0, Math.min(40, idempotencyKey.length())),
                        validTraceparent,
                        mandate.getMandateId());
                return "walletTx=" + view.outboxEventId() + ",debited=" + view.walletDebitedMinorUnits();
            case LOAN_OFFER_QUOTE:
                int quoteTerm = request.termMonths() != null ? request.termMonths() : 12;
                return "quoteRef=q-" + orderId + ",lender=" + request.counterpartyId()
                        + ",term=" + quoteTerm + ",apr=" + DEFAULT_APR;
            case LOAN_OFFER_ACCEPT_HITL:
                if (loanManagementService == null) {
                    throw new IllegalStateException("LoanManagementService is required for LOAN_OFFER_ACCEPT_HITL");
                }
                int term = request.termMonths() != null ? request.termMonths() : 12;
                BigDecimal major = new BigDecimal(minorAmount, 2);
                LoanResponse loan = loanManagementService.createLoanApplication(
                        new CreateLoanRequest(
                                mandate.getCustomerRef(),
                                major,
                                request.currency(),
                                DEFAULT_APR,
                                term));
                return "loanId=" + loan.loanId() + ",status=" + loan.status();
            case LOAN_UNDERWRITING_EVALUATE:
                return "underwritingDecision=ELIGIBLE,customerRef=" + mandate.getCustomerRef();
            default:
                throw new IllegalArgumentException("Unsupported LEND MCP operation: " + operation);
        }
    }
}
