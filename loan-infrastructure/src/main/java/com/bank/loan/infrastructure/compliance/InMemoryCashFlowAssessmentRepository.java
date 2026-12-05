package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.CashFlowAssessmentRepository;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingAssessment;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryCashFlowAssessmentRepository implements CashFlowAssessmentRepository {

    private final Map<String, CashFlowUnderwritingAssessment> store = new ConcurrentHashMap<>();

    @Override
    public CashFlowUnderwritingAssessment save(CashFlowUnderwritingAssessment assessment) {
        store.put(assessment.assessmentId(), assessment);
        return assessment;
    }

    @Override
    public Optional<CashFlowUnderwritingAssessment> findById(String assessmentId) {
        return Optional.ofNullable(store.get(assessmentId));
    }
}
