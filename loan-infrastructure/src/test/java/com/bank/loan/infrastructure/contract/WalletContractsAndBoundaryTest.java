package com.bank.loan.infrastructure.contract;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class WalletContractsAndBoundaryTest {

    @Test
    void walletOpenApiAndAsyncApiAndManifestAreValidAndComplete() throws IOException {
        String openApi = readRepoFile("api/openapi/wallet-ledger-v1.yaml");
        assertThat(openApi).startsWith("openapi: 3.1.0");
        assertThat(openApi).contains("jsonSchemaDialect: https://json-schema.org/draft/2020-12/schema");
        assertThat(openApi).contains("/api/v1/wallets:");
        assertThat(openApi).contains("/api/v1/wallets/{walletId}:");
        assertThat(openApi).contains("/api/v1/wallets/{walletId}/top-ups:");
        assertThat(openApi).contains("/api/v1/wallets/{walletId}/checkout-payments:");
        assertThat(openApi).contains("/api/v1/wallets/{walletId}/refunds:");
        assertThat(openApi).contains("X-FAPI-Interaction-ID");
        assertThat(openApi).contains("DPoP");
        assertThat(openApi).contains("Idempotency-Key");
        assertThat(openApi).contains("application/problem+json");
        assertThat(openApi).doesNotContain("OPEN_FINANCE_VRP");

        String asyncApi = readRepoFile("api/asyncapi/wallet-ledger-v1.yaml");
        assertThat(asyncApi).startsWith("asyncapi: 3.0.0");
        assertThat(asyncApi).contains("evt.acc.account.v1");
        assertThat(asyncApi).contains("evt.wallet.topped-up.v1");
        assertThat(asyncApi).contains("evt.wallet.debited.v1");
        assertThat(asyncApi).contains("evt.wallet.refunded.v1");
        assertThat(asyncApi).contains("ce_id");
        assertThat(asyncApi).contains("ce_type");
        assertThat(asyncApi).contains("traceparent");
        assertThat(asyncApi).contains("mandateid");

        String manifest = readRepoFile("api-manifest.yaml");
        assertThat(manifest).contains("api/openapi/wallet-ledger-v1.yaml");
        assertThat(manifest).contains("api/asyncapi/wallet-ledger-v1.yaml");
    }

    @Test
    void walletProductionSourcesHaveZeroOpenFinanceOrOpfDependencies() throws IOException {
        Path root = locateRepoRoot();
        List<Path> walletDirs = List.of(
                root.resolve("loan-domain/src/main/java/com/bank/loan/domain/wallet"),
                root.resolve("loan-application/src/main/java/com/bank/loan/application/wallet"),
                root.resolve("loan-infrastructure/src/main/java/com/bank/loan/infrastructure/wallet")
        );

        for (Path dir : walletDirs) {
            assertThat(Files.exists(dir)).as("Wallet source dir must exist: %s", dir).isTrue();
            try (Stream<Path> walk = Files.walk(dir)) {
                List<Path> javaFiles = walk.filter(p -> p.toString().endsWith(".java")).toList();
                assertThat(javaFiles).isNotEmpty();
                for (Path file : javaFiles) {
                    String content = Files.readString(file);
                    assertThat(content).doesNotContain("openfinance");
                    assertThat(content).doesNotContain("opf.");
                    assertThat(content).doesNotContain("vrp");
                }
            }
        }
    }

    private static String readRepoFile(String relative) throws IOException {
        return Files.readString(locateRepoRoot().resolve(relative));
    }

    private static Path locateRepoRoot() throws IOException {
        List<Path> candidates = List.of(Path.of("."), Path.of(".."), Path.of("../.."));
        for (Path c : candidates) {
            if (Files.exists(c.resolve("settings.gradle"))) {
                return c.toAbsolutePath().normalize();
            }
        }
        throw new IOException("Unable to locate repo root");
    }
}
