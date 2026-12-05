package com.bank.loan.infrastructure.contract;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CreditComplianceContractsAndBoundaryTest {

    @Test
    void complianceOpenApiAndAsyncApiAndManifestAreValidAndComplete() throws IOException {
        String openApi = readRepoFile("api/openapi/credit-compliance-underwriting-v1.yaml");
        assertThat(openApi).startsWith("openapi: 3.1.0");
        assertThat(openApi).contains("jsonSchemaDialect: https://json-schema.org/draft/2020-12/schema");
        assertThat(openApi).doesNotContain("nullable: true");
        assertThat(openApi).contains("/api/v1/credit-compliance/disclosures:");
        assertThat(openApi).contains("/api/v1/credit-compliance/disclosures/{disclosureId}:");
        assertThat(openApi).contains("/api/v1/underwriting/cash-flow-assessments:");
        assertThat(openApi).contains("/api/v1/underwriting/cash-flow-assessments/{assessmentId}:");
        assertThat(openApi).contains("/api/v1/credit-compliance/outbox:");
        assertThat(openApi).contains("X-FAPI-Interaction-ID");
        assertThat(openApi).contains("DPoP");
        assertThat(openApi).contains("Idempotency-Key");
        assertThat(openApi).contains("application/problem+json");

        String asyncApi = readRepoFile("api/asyncapi/credit-compliance-underwriting-v1.yaml");
        assertThat(asyncApi).startsWith("asyncapi: 3.0.0");
        assertThat(asyncApi).contains("evt.ln.pre-contract-disclosed.v1");
        assertThat(asyncApi).contains("evt.rsk.risk.v1");
        assertThat(asyncApi).contains("evt.rsk.underwriting-denied.v1");
        assertThat(asyncApi).contains("additionalProperties: false");
        assertThat(asyncApi).contains("ce_id");
        assertThat(asyncApi).contains("ce_type");
        assertThat(asyncApi).contains("traceparent");
        assertThat(asyncApi).contains("mandateid");
        assertThat(asyncApi).contains("dataclass");

        String manifest = readRepoFile("api-manifest.yaml");
        assertThat(manifest).contains("api/openapi/credit-compliance-underwriting-v1.yaml");
        assertThat(manifest).contains("api/asyncapi/credit-compliance-underwriting-v1.yaml");
    }

    @Test
    void complianceAndUnderwritingSourcesStayStrictlyWithinLendFamily() throws IOException {
        Path root = locateRepoRoot();
        List<Path> dirs = List.of(
                root.resolve("loan-domain/src/main/java/com/bank/loan/domain/compliance"),
                root.resolve("loan-domain/src/main/java/com/bank/loan/domain/underwriting"),
                root.resolve("loan-application/src/main/java/com/bank/loan/application/compliance"),
                root.resolve("loan-infrastructure/src/main/java/com/bank/loan/infrastructure/compliance")
        );

        for (Path dir : dirs) {
            assertThat(Files.exists(dir)).as("Compliance dir must exist: %s", dir).isTrue();
            try (Stream<Path> walk = Files.walk(dir)) {
                List<Path> javaFiles = walk.filter(p -> p.toString().endsWith(".java")).toList();
                assertThat(javaFiles).isNotEmpty();
                for (Path file : javaFiles) {
                    String content = Files.readString(file);
                    String lower = content.toLowerCase();
                    assertThat(lower).doesNotContain("openfinance");
                    assertThat(lower).doesNotContain("opf.");
                    assertThat(lower).doesNotContain("evpnc");
                    assertThat(lower).doesNotContain("vrp");
                    if (file.getFileName().toString().endsWith("Controller.java")) {
                        assertThat(content).doesNotContainPattern("Map<\\s*String\\s*,\\s*Object\\s*>");
                    }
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
