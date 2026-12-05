package com.bank.loan.infrastructure.wallet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public class JwtWalletAccessTokenVerifier implements WalletAccessTokenVerifier {

    private final RSAPublicKey rsaPublicKey;
    private final ObjectMapper objectMapper;

    public JwtWalletAccessTokenVerifier(RSAPublicKey rsaPublicKey, ObjectMapper objectMapper) {
        this.rsaPublicKey = rsaPublicKey;
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public WalletAccessTokenClaims verify(String authorizationHeader, Instant now) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            throw new WalletAuthenticationException("Missing Authorization header");
        }
        String token = extractToken(authorizationHeader.trim());
        String[] parts = token.split("\\.");
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw new WalletAuthenticationException("Malformed JWT access token");
        }

        JsonNode header = decodeJson(parts[0], "JWT header");
        String alg = text(header, "alg");
        if (alg == null || "none".equalsIgnoreCase(alg)) {
            throw new WalletAuthenticationException("Unsupported or missing JWT alg");
        }
        if (rsaPublicKey == null) {
            throw new WalletAuthenticationException("Access token verifier key not configured");
        }
        if (!"RS256".equals(alg)) {
            throw new WalletAuthenticationException("Access token alg must be RS256");
        }
        verifyRsaSignature(parts[0] + "." + parts[1], parts[2], rsaPublicKey);

        JsonNode claims = decodeJson(parts[1], "JWT claims");
        JsonNode expNode = claims.get("exp");
        if (expNode == null || !expNode.canConvertToLong()) {
            throw new WalletAuthenticationException("Access token missing exp claim");
        }
        if (expNode.asLong() <= now.getEpochSecond()) {
            throw new WalletAuthenticationException("Access token expired");
        }

        String subject = text(claims, "sub");
        if (subject == null || subject.isBlank()) {
            throw new WalletAuthenticationException("Access token missing sub claim");
        }

        Set<String> roles = extractRoles(claims);
        if (roles.isEmpty()) {
            throw new WalletAuthenticationException("Access token missing roles claim");
        }

        String jkt = null;
        JsonNode cnf = claims.get("cnf");
        if (cnf != null && cnf.isObject()) {
            jkt = text(cnf, "jkt");
        }

        return new WalletAccessTokenClaims(
                subject, Collections.unmodifiableSet(new LinkedHashSet<>(roles)), Optional.ofNullable(jkt));
    }

    private static String extractToken(String header) {
        if (header.startsWith("DPoP ")) {
            return header.substring("DPoP ".length()).trim();
        }
        if (header.startsWith("Bearer ")) {
            return header.substring("Bearer ".length()).trim();
        }
        throw new WalletAuthenticationException("Authorization scheme must be DPoP or Bearer");
    }

    private JsonNode decodeJson(String base64Url, String label) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(base64Url);
            return objectMapper.readTree(decoded);
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Invalid " + label, ex);
        }
    }

    private static void verifyRsaSignature(String signingInput, String signatureB64, RSAPublicKey publicKey) {
        try {
            byte[] signatureBytes = Base64.getUrlDecoder().decode(signatureB64);
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey);
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(signatureBytes)) {
                throw new WalletAuthenticationException("Invalid access token signature");
            }
        } catch (WalletAuthenticationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Failed to verify access token signature", ex);
        }
    }

    private static Set<String> extractRoles(JsonNode claims) {
        Set<String> roles = new LinkedHashSet<>();
        addArrayRoles(claims.get("roles"), roles);
        addArrayRoles(claims.get("authorities"), roles);
        if (roles.isEmpty()) {
            String scope = text(claims, "scope");
            if (scope != null) {
                for (String token : scope.split("\\s+")) {
                    if (!token.isBlank()) {
                        roles.add(token.trim());
                    }
                }
            }
        }
        return roles;
    }

    private static void addArrayRoles(JsonNode node, Set<String> roles) {
        if (node != null && node.isArray()) {
            for (JsonNode entry : node) {
                if (entry.isTextual() && !entry.asText().isBlank()) {
                    roles.add(entry.asText().trim());
                }
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child != null && child.isTextual() ? child.asText() : null;
    }
}
