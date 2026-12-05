package com.bank.loan.infrastructure.contract;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CardQrContractsAndManifestTest {

    private static final Set<String> FORBIDDEN_PII_FIELDS = Set.of(
            "rawPan", "pan", "cardNumber", "cvv", "cvv2", "pin", "tckn", "iban"
    );

    @Test
    @SuppressWarnings("unchecked")
    void cashbackCardQrSpecsAndManifestAndReadmeStaySynchronizedWithoutCrossFamilyCoupling() throws IOException {
        Path root = locateRepoRoot();
        String openApiRaw = Files.readString(root.resolve("api/openapi/cashback-card-qr-v1.yaml"));
        assertThat(openApiRaw).doesNotContain("nullable: true");
        assertThat(openApiRaw).contains("X-FAPI-Interaction-ID").contains("DPoP").contains("dpopAuth");
        Map<String, Object> openApi = new Yaml().load(openApiRaw);
        assertThat(openApi.get("openapi")).isEqualTo("3.1.0");
        assertThat(openApi.get("jsonSchemaDialect")).isEqualTo("https://json-schema.org/draft/2020-12/schema");

        Map<String, Object> paths = (Map<String, Object>) openApi.get("paths");
        assertThat(paths.keySet()).containsExactlyInAnyOrder(
                "/api/v1/cashback/earn",
                "/api/v1/cashback/clawback",
                "/api/v1/virtual-cards",
                "/api/v1/virtual-cards/{cardId}/freeze",
                "/api/v1/pos-payments/authorize",
                "/api/v1/pos-payments/{txId}/capture"
        );

        Map<String, Object> oaSchemas = (Map<String, Object>)
                ((Map<String, Object>) openApi.get("components")).get("schemas");
        assertAllObjectsDisallowExtraPropertiesAndPii(oaSchemas);

        String asyncApiRaw = Files.readString(root.resolve("api/asyncapi/cashback-card-qr-v1.yaml"));
        assertThat(asyncApiRaw).doesNotContain("nullable: true");
        Map<String, Object> asyncApi = new Yaml().load(asyncApiRaw);
        assertThat(asyncApi.get("asyncapi")).isEqualTo("3.0.0");
        Map<String, Object> aaSchemas = (Map<String, Object>)
                ((Map<String, Object>) asyncApi.get("components")).get("schemas");
        assertAllObjectsDisallowExtraPropertiesAndPii(aaSchemas);

        String manifest = Files.readString(root.resolve("api-manifest.yaml"));
        assertThat(manifest).contains("api/openapi/cashback-card-qr-v1.yaml");
        assertThat(manifest).contains("api/asyncapi/cashback-card-qr-v1.yaml");

        String readme = Files.readString(root.resolve("README.md"));
        assertThat(readme).contains("LN-15").contains("LN-16").contains("cashback-card-qr");
        assertThat(readme).doesNotContain("/" + "Users/");
        assertThat(readme).doesNotContain("/" + "home/");
        Matcher linkMatcher = Pattern.compile("\\[[^\\]]+\\]\\(([^)]+)\\)").matcher(readme);
        while (linkMatcher.find()) {
            String link = linkMatcher.group(1).split("#")[0];
            if (link.isBlank() || link.startsWith("http://") || link.startsWith("https://")) {
                continue;
            }
            assertThat(Files.exists(root.resolve(link)))
                    .as("Broken README link: %s", link)
                    .isTrue();
        }
    }

    @Test
    void cardQrSourcesHaveZeroCrossFamilyOrPubSubDependencies() throws IOException {
        Path root = locateRepoRoot();
        for (String rel : List.of(
                "loan-domain/src/main/java/com/bank/loan/domain/cardqr",
                "loan-application/src/main/java/com/bank/loan/application/cardqr",
                "loan-infrastructure/src/main/java/com/bank/loan/infrastructure/cardqr")) {
            Path dir = root.resolve(rel);
            assertThat(Files.exists(dir)).isTrue();
            try (Stream<Path> walk = Files.walk(dir)) {
                List<Path> files = walk.filter(p -> p.toString().endsWith(".java")).toList();
                assertThat(files).isNotEmpty();
                for (Path file : files) {
                    String content = Files.readString(file);
                    assertThat(content).doesNotContain("openfinance")
                            .doesNotContain("opf.")
                            .doesNotContain("cbdc")
                            .doesNotContain("evpnc")
                            .doesNotContain("vrp")
                            .doesNotContain("RedisMessageListenerContainer")
                            .doesNotContain("convertAndSend");
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertAllObjectsDisallowExtraPropertiesAndPii(Map<String, Object> schemas) {
        for (Map.Entry<String, Object> entry : schemas.entrySet()) {
            Map<String, Object> schema = (Map<String, Object>) entry.getValue();
            if ("object".equals(schema.get("type"))) {
                assertThat(schema.get("additionalProperties"))
                        .as("Schema %s must set additionalProperties: false", entry.getKey())
                        .isEqualTo(Boolean.FALSE);
                Map<String, Object> props = (Map<String, Object>) schema.get("properties");
                assertThat(props.keySet()).doesNotContainAnyElementsOf(FORBIDDEN_PII_FIELDS);
            }
        }
    }

    private static Path locateRepoRoot() throws IOException {
        for (Path candidate : List.of(Path.of("."), Path.of(".."), Path.of("../.."))) {
            if (Files.exists(candidate.resolve("settings.gradle"))) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        throw new IOException("Unable to locate repo root");
    }
}
