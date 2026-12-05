package com.bank.loan.application.compliance;

import java.util.List;

public record ComplianceOutboxSnapshotResponse(List<ComplianceOutboxMessage> events) {
}
