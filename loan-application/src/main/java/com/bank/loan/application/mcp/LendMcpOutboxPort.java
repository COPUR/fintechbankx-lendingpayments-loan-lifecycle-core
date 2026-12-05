package com.bank.loan.application.mcp;

import java.util.List;

/**
 * Outbox port publishing LEND mandate & MCP events with broker ACK verification.
 */
public interface LendMcpOutboxPort {

    void enqueueAndPublish(LendMcpOutboxMessage message);

    List<LendMcpOutboxMessage> snapshot();
}
