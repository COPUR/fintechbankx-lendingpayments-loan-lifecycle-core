package com.bank.loan.infrastructure.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WalletSecurityFilterAndVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final KeyPair RSA_ACCESS_KP = generateRsaKeyPair();
    private static final KeyPair RSA_DPOP_KP = generateRsaKeyPair();
    private static final KeyPair OTHER_RSA_KP = generateRsaKeyPair();

    @Test
    void jwtVerifierAcceptsValidRsaAndScopeClaimsAndRejectsMalformedOrExpiredTokens() throws Exception {
        JwtWalletAccessTokenVerifier verifier =
                new JwtWalletAccessTokenVerifier((RSAPublicKey) RSA_ACCESS_KP.getPublic(), MAPPER);
        JwtWalletAccessTokenVerifier unsignedVerifier =
                new JwtWalletAccessTokenVerifier(null, MAPPER);

        String validBearer = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of("sub", "user-1", "scope", "CUSTOMER BANKER", "exp", NOW.plusSeconds(60).getEpochSecond()),
                RSA_ACCESS_KP.getPrivate());
        WalletAccessTokenClaims scopeClaims = verifier.verify(validBearer, NOW);
        assertThat(scopeClaims.subject()).isEqualTo("user-1");
        assertThat(scopeClaims.roles()).containsExactly("CUSTOMER", "BANKER");
        assertThat(scopeClaims.dpopJkt()).isEmpty();

        String expired = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of("sub", "user-1", "roles", List.of("CUSTOMER"), "exp", NOW.minusSeconds(1).getEpochSecond()),
                RSA_ACCESS_KP.getPrivate());
        assertThatThrownBy(() -> verifier.verify(expired, NOW))
                .isInstanceOf(WalletAuthenticationException.class)
                .hasMessageContaining("expired");

        String wrongSig = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of("sub", "user-1", "roles", List.of("CUSTOMER"), "exp", NOW.plusSeconds(60).getEpochSecond()),
                OTHER_RSA_KP.getPrivate());
        assertThatThrownBy(() -> verifier.verify(wrongSig, NOW))
                .isInstanceOf(WalletAuthenticationException.class)
                .hasMessageContaining("signature");

        String algNone = "Bearer " + encodeJson(Map.of("alg", "none")) + "."
                + encodeJson(Map.of("sub", "u", "exp", NOW.plusSeconds(60).getEpochSecond())) + ".sig";
        assertThatThrownBy(() -> unsignedVerifier.verify(algNone, NOW))
                .isInstanceOf(WalletAuthenticationException.class);

        assertThatThrownBy(() -> verifier.verify("Basic abc", NOW))
                .isInstanceOf(WalletAuthenticationException.class);
        assertThatThrownBy(() -> verifier.verify("Bearer not-a-jwt", NOW))
                .isInstanceOf(WalletAuthenticationException.class);

        String missingExp = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256"),
                Map.of("sub", "user-1", "roles", List.of("CUSTOMER")),
                RSA_ACCESS_KP.getPrivate());
        assertThatThrownBy(() -> verifier.verify(missingExp, NOW))
                .isInstanceOf(WalletAuthenticationException.class);

        String missingSub = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256"),
                Map.of("roles", List.of("CUSTOMER"), "exp", NOW.plusSeconds(60).getEpochSecond()),
                RSA_ACCESS_KP.getPrivate());
        assertThatThrownBy(() -> verifier.verify(missingSub, NOW))
                .isInstanceOf(WalletAuthenticationException.class);

        String missingRoles = "Bearer " + signRsaJwt(
                Map.of("alg", "RS256"),
                Map.of("sub", "user-1", "exp", NOW.plusSeconds(60).getEpochSecond()),
                RSA_ACCESS_KP.getPrivate());
        assertThatThrownBy(() -> verifier.verify(missingRoles, NOW))
                .isInstanceOf(WalletAuthenticationException.class);
    }

    @Test
    void dpopFilterSupportsRsaDpopProofsSkipsNonWalletRoutesAndRejectsInvalidProofs() throws Exception {
        JwtWalletAccessTokenVerifier verifier =
                new JwtWalletAccessTokenVerifier((RSAPublicKey) RSA_ACCESS_KP.getPublic(), MAPPER);
        AuthenticationEntryPoint entryPoint = new WalletSecurityConfig()
                .walletAuthenticationEntryPoint(new StaticListableBeanFactory(Map.of("mapper", MAPPER))
                        .getBeanProvider(ObjectMapper.class));
        WalletFapiDpopFilter filter = new WalletFapiDpopFilter(
                verifier, MAPPER, Clock.fixed(NOW, ZoneOffset.UTC), entryPoint);

        // Non-wallet routes bypass WalletFapiDpopFilter
        MockHttpServletRequest nonWalletReq = new MockHttpServletRequest("GET", "/api/v1/loans/L-1");
        FilterChain nonWalletChain = mock(FilterChain.class);
        filter.doFilter(nonWalletReq, new MockHttpServletResponse(), nonWalletChain);
        verify(nonWalletChain).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        // Valid RSA DPoP proof + matching cnf.jkt + ath succeeds
        RSAPublicKey dpopRsaPub = (RSAPublicKey) RSA_DPOP_KP.getPublic();
        String rsaJkt = computeRsaJkt(dpopRsaPub);
        String rawAccessToken = signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of(
                        "sub", "rsa-user",
                        "authorities", List.of("ROLE_BANKER"),
                        "exp", NOW.plusSeconds(60).getEpochSecond(),
                        "cnf", Map.of("jkt", rsaJkt)),
                RSA_ACCESS_KP.getPrivate());
        String accessToken = "DPoP " + rawAccessToken;
        String validAth = computeAth(rawAccessToken);
        String validJti = UUID.randomUUID().toString();
        String validRsaDpop = signRsaDpop(
                dpopRsaPub,
                RSA_DPOP_KP.getPrivate(),
                "dpop+jwt",
                "RS256",
                validJti,
                "GET",
                "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(),
                validAth);

        MockHttpServletRequest validReq = new MockHttpServletRequest("GET", "/api/v1/wallets/WAL-9");
        validReq.setServerName("localhost");
        validReq.setServerPort(80);
        validReq.addHeader("Authorization", accessToken);
        validReq.addHeader("DPoP", validRsaDpop);
        validReq.addHeader("X-FAPI-Interaction-ID", UUID.randomUUID().toString());
        FilterChain validChain = mock(FilterChain.class);
        filter.doFilter(validReq, new MockHttpServletResponse(), validChain);
        verify(validChain).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        // Replaying same jti, stale iat, wrong htu, wrong typ, wrong ath, missing ath, missing cnf.jkt all yield 401
        assertRejected401(filter, accessToken, validRsaDpop, "replayed jti");

        String staleDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.minusSeconds(600).getEpochSecond(), validAth);
        assertRejected401(filter, accessToken, staleDpop, "stale iat");

        String wrongHtuDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/OTHER",
                NOW.getEpochSecond(), validAth);
        assertRejected401(filter, accessToken, wrongHtuDpop, "wrong htu");

        String wrongTypDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "JWT", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), validAth);
        assertRejected401(filter, accessToken, wrongTypDpop, "wrong typ");

        String wrongAthDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), "wrong-access-token-hash");
        assertRejected401(filter, accessToken, wrongAthDpop, "wrong ath");

        String missingAthDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), null);
        assertRejected401(filter, accessToken, missingAthDpop, "missing ath");

        String unboundRawToken = signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of("sub", "rsa-user", "authorities", List.of("ROLE_BANKER"),
                        "exp", NOW.plusSeconds(60).getEpochSecond()),
                RSA_ACCESS_KP.getPrivate());
        String unboundDpopSchemeToken = "DPoP " + unboundRawToken;
        String unboundTokenDpop = signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), computeAth(unboundRawToken));
        assertRejected401(filter, unboundDpopSchemeToken, unboundTokenDpop, "DPoP token missing cnf.jkt");

        String wrongSigDpop = signRsaDpop(
                dpopRsaPub, OTHER_RSA_KP.getPrivate(), "dpop+jwt", "RS256",
                UUID.randomUUID().toString(), "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), validAth);
        assertRejected401(filter, accessToken, wrongSigDpop, "wrong sig");

        assertRejected401(filter, accessToken, "bad.jwt", "malformed dpop");

        // Bounded jti replay cache evicts oldest entry when capacity reached and rejects unsupported schemes
        WalletFapiDpopFilter smallCacheFilter = new WalletFapiDpopFilter(
                verifier, MAPPER, Clock.fixed(NOW, ZoneOffset.UTC), entryPoint, 2);
        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest boundedReq = new MockHttpServletRequest("GET", "/api/v1/wallets/WAL-9");
            boundedReq.setServerName("localhost");
            boundedReq.setServerPort(80);
            boundedReq.addHeader("Authorization", accessToken);
            boundedReq.addHeader("DPoP", signRsaDpop(
                    dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                    "bounded-jti-" + i, "GET", "http://localhost/api/v1/wallets/WAL-9",
                    NOW.getEpochSecond(), validAth));
            smallCacheFilter.doFilter(boundedReq, new MockHttpServletResponse(), mock(FilterChain.class));
        }
        assertRejected401(smallCacheFilter, accessToken, signRsaDpop(
                dpopRsaPub, RSA_DPOP_KP.getPrivate(), "dpop+jwt", "RS256",
                "bounded-jti-2", "GET", "http://localhost/api/v1/wallets/WAL-9",
                NOW.getEpochSecond(), validAth), "bounded latest jti replay");
        assertRejected401(smallCacheFilter, "Basic dXNlcjpwYXNz", validRsaDpop, "Basic scheme rejected");
    }

    private static void assertRejected401(
            WalletFapiDpopFilter filter,
            String authHeader,
            String dpopHeader,
            String label) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/wallets/WAL-9");
        req.setServerName("localhost");
        req.setServerPort(80);
        req.addHeader("Authorization", authHeader);
        req.addHeader("DPoP", dpopHeader);
        req.addHeader("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, mock(FilterChain.class));
        assertThat(res.getStatus()).as(label).isEqualTo(401);
        assertThat(res.getContentType()).isEqualTo("application/problem+json");
        assertThat(MAPPER.readTree(res.getContentAsString()).get("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    private static String signRsaDpop(
            RSAPublicKey publicKey,
            PrivateKey privateKey,
            String typ,
            String alg,
            String jti,
            String htm,
            String htu,
            long iat,
            String ath) throws Exception {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("n", base64UrlUnsigned(publicKey.getModulus()));
        jwk.put("e", base64UrlUnsigned(publicKey.getPublicExponent()));
        Map<String, Object> header = Map.of("typ", typ, "alg", alg, "jwk", jwk);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jti", jti);
        payload.put("htm", htm);
        payload.put("htu", htu);
        payload.put("iat", iat);
        if (ath != null) {
            payload.put("ath", ath);
        }
        return signRsaJwt(header, payload, privateKey);
    }

    private static String computeAth(String rawAccessToken) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(rawAccessToken.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static String signRsaJwt(Map<String, Object> header, Map<String, Object> payload, PrivateKey key)
            throws Exception {
        String input = encodeJson(header) + "." + encodeJson(payload);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    private static String encodeJson(Map<String, Object> data) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MAPPER.writeValueAsBytes(data));
    }

    private static String computeRsaJkt(RSAPublicKey publicKey) throws Exception {
        String canonical = String.format(
                "{\"e\":\"%s\",\"kty\":\"RSA\",\"n\":\"%s\"}",
                base64UrlUnsigned(publicKey.getPublicExponent()),
                base64UrlUnsigned(publicKey.getModulus()));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
