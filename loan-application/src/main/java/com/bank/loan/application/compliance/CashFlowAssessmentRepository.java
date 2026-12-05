package com.bank.loan.application.compliance;

import com.bank.loan.domain.underwriting.CashFlowUnderwritingAssessment;

import java.util.Optional;

public interface CashFlowAssessmentRepository {

    CashFlowUnderwritingAssessment save(CashFlowUnderwritingAssessment assessment);

    Optional<CashFlowUnderwritingAssessment> findById(String assessmentId);
}
