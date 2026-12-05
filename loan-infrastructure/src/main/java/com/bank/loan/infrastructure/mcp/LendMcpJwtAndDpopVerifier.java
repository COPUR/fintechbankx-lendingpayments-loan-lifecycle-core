package com.bank.loan.infrastructure.mcp;

import com.bank.loan.infrastructure.wallet.WalletAuthenticationException;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Cryptographic JWT (RS256/ES256 allow-list, CWE-347-proof) and RFC 9449 DPoP proof verifier
 * with cnf.jkt thumbprint binding and jti replay cache for LEND MCP endpoints.
 */
@Component
public class LendMcpJwtAndDpopVerifier {

    public static final String DEFAULT_EXPECTED_ISSUER = "https://auth.fintechbankx.internal";
    public static final String DEFAULT_EXPECTED_AUDIENCE = "lend-mandate-mcp";
    private static final int DEFAULT_MAX_DPOP_JTI_CACHE = 10_000;

    private static final Set<JWSAlgorithm> ALLOWED_ALGS = Set.of(JWSAlgorithm.ES256, JWSAlgorithm.RS256);
    private static final long MAX_IAT_PAST_SECONDS = 300L;
    private static final long MAX_IAT_FUTURE_SECONDS = 60L;

    public record VerifiedCaller(String subject, Set<String> roles, String dpopThumbprint) {
    }

    private final LendMcpAuthJwkRegistry jwkRegistry;
    private final Clock clock;
    private final String expectedIssuer;
    private final String expectedAudience;
    private final int maxSeenDpopJtis;
    private final ConcurrentMap<String, Instant> seenDpopJtis = new ConcurrentHashMap<>();

    @Autowired
    public LendMcpJwtAndDpopVerifier(
            LendMcpAuthJwkRegistry jwkRegistry,
            Clock clock,
            Environment environment) {
        this(
                jwkRegistry,
                clock,
                environment.getProperty("lend.mcp.security.expected-issuer", DEFAULT_EXPECTED_ISSUER),
                environment.getProperty("lend.mcp.security.expected-audience", DEFAULT_EXPECTED_AUDIENCE),
                DEFAULT_MAX_DPOP_JTI_CACHE);
    }

    public LendMcpJwtAndDpopVerifier(LendMcpAuthJwkRegistry jwkRegistry, Clock clock) {
        this(jwkRegistry, clock, DEFAULT_EXPECTED_ISSUER, DEFAULT_EXPECTED_AUDIENCE, DEFAULT_MAX_DPOP_JTI_CACHE);
    }

    public LendMcpJwtAndDpopVerifier(
            LendMcpAuthJwkRegistry jwkRegistry,
            Clock clock,
            String expectedIssuer,
            String expectedAudience,
            int maxSeenDpopJtis) {
        this.jwkRegistry = Objects.requireNonNull(jwkRegistry, "jwkRegistry must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        if (expectedIssuer == null || expectedIssuer.isBlank()) {
            throw new IllegalArgumentException("expectedIssuer must not be blank");
        }
        if (expectedAudience == null || expectedAudience.isBlank()) {
            throw new IllegalArgumentException("expectedAudience must not be blank");
        }
        if (maxSeenDpopJtis <= 0) {
            throw new IllegalArgumentException("maxSeenDpopJtis must be positive");
        }
        this.expectedIssuer = expectedIssuer.trim();
        this.expectedAudience = expectedAudience.trim();
        this.maxSeenDpopJtis = maxSeenDpopJtis;
    }

    public VerifiedCaller verify(
            HttpServletRequest request,
            String authorizationHeader,
            String dpopHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "DPoP ", 0, 5)) {
            throw new WalletAuthenticationException("Authorization header must use DPoP scheme");
        }
        String rawAccessToken = authorizationHeader.substring(5).trim();
        if (rawAccessToken.isBlank()) {
            throw new WalletAuthenticationException("Blank DPoP access token");
        }
        if (dpopHeader == null || dpopHeader.isBlank()) {
            throw new WalletAuthenticationException("Missing DPoP proof header");
        }

        SignedJWT accessJwt = parseSignedJwt(rawAccessToken, "Malformed JWT access token");
        verifyAccessTokenSignature(accessJwt);
        JWTClaimsSet accessClaims = extractClaims(accessJwt, "Malformed JWT claims");
        Instant now = clock.instant();
        validateTemporalClaims(accessClaims, now);
        validateIssuerAndAudience(accessClaims);

        String subject = accessClaims.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new WalletAuthenticationException("Access token missing sub claim");
        }
        Set<String> roles = extractRoles(accessClaims);
        if (roles.isEmpty()) {
            throw new WalletAuthenticationException("Access token missing roles claim");
        }
        String expectedJkt = extractRequiredCnfJkt(accessClaims);

        verifyDpopProof(request, dpopHeader.trim(), rawAccessToken, expectedJkt, now);
        return new VerifiedCaller(subject.trim(), Set.copyOf(roles), expectedJkt);
    }

    private void verifyAccessTokenSignature(SignedJWT accessJwt) {
        JWSAlgorithm alg = assertAllowedAlg(accessJwt.getHeader(), "Unsupported or disallowed JWT alg");
        String kid = accessJwt.getHeader().getKeyID();
        List<JWK> candidates = jwkRegistry.findCandidates(kid);
        if (candidates.isEmpty() || ((kid == null || kid.isBlank()) && candidates.size() != 1)) {
            throw new WalletAuthenticationException("No unambiguous trusted public key matched access token");
        }
        WalletAuthenticationException lastError = null;
        for (JWK candidate : candidates) {
            try {
                verifyWithPublicJwk(accessJwt, candidate, alg, "Invalid access token signature");
                return;
            } catch (WalletAuthenticationException ex) {
                lastError = ex;
            }
        }
        throw lastError != null ? lastError : new WalletAuthenticationException("Invalid access token signature");
    }

    private void validateIssuerAndAudience(JWTClaimsSet claims) {
        String issuer = claims.getIssuer();
        if (issuer == null || !expectedIssuer.equals(issuer.trim())) {
            throw new WalletAuthenticationException("Access token iss claim mismatch");
        }
        List<String> audiences = claims.getAudience();
        if (audiences == null || !audiences.contains(expectedAudience)) {
            throw new WalletAuthenticationException("Access token aud claim mismatch");
        }
    }

    private static void validateTemporalClaims(JWTClaimsSet claims, Instant now) {
        Date exp = claims.getExpirationTime();
        if (exp == null || !exp.toInstant().isAfter(now)) {
            throw new WalletAuthenticationException("Access token missing or expired exp claim");
        }
        Date nbf = claims.getNotBeforeTime();
        if (nbf != null && nbf.toInstant().isAfter(now.plusSeconds(MAX_IAT_FUTURE_SECONDS))) {
            throw new WalletAuthenticationException("Access token not yet valid");
        }
    }

    private void verifyDpopProof(
            HttpServletRequest request,
            String rawDpop,
            String rawAccessToken,
            String expectedJkt,
            Instant now) {
        SignedJWT dpopJwt = parseSignedJwt(rawDpop, "Malformed DPoP proof JWT");
        JWSHeader header = dpopJwt.getHeader();
        if (header.getType() == null || !"dpop+jwt".equalsIgnoreCase(header.getType().getType())) {
            throw new WalletAuthenticationException("DPoP header typ must be dpop+jwt");
        }
        JWSAlgorithm alg = assertAllowedAlg(header, "Unsupported DPoP alg");
        JWK proofJwk = header.getJWK();
        assertPublicAsymmetricJwk(proofJwk, "DPoP proof must include public EC or RSA JWK");
        verifyWithPublicJwk(dpopJwt, proofJwk, alg, "Invalid DPoP proof signature");

        try {
            String actualJkt = proofJwk.computeThumbprint().toString();
            if (!MessageDigest.isEqual(
                    expectedJkt.getBytes(StandardCharsets.US_ASCII),
                    actualJkt.getBytes(StandardCharsets.US_ASCII))) {
                throw new WalletAuthenticationException(
                        "DPoP proof key thumbprint does not match cnf.jkt");
            }
        } catch (JOSEException ex) {
            throw new WalletAuthenticationException("Failed computing DPoP JWK thumbprint", ex);
        }

        JWTClaimsSet dpopClaims = extractClaims(dpopJwt, "Malformed DPoP claims");
        String htm = stringClaim(dpopClaims, "htm");
        if (htm == null || !htm.equalsIgnoreCase(request.getMethod())) {
            throw new WalletAuthenticationException("DPoP htm does not match HTTP method");
        }
        String htu = stringClaim(dpopClaims, "htu");
        String expectedHtu = normalizeRequestHtu(request);
        if (htu == null || !normalizeUriString(htu).equals(expectedHtu)) {
            throw new WalletAuthenticationException("DPoP htu does not match target URI");
        }

        Date iat = dpopClaims.getIssueTime();
        if (iat == null
                || iat.toInstant().isBefore(now.minusSeconds(MAX_IAT_PAST_SECONDS))
                || iat.toInstant().isAfter(now.plusSeconds(MAX_IAT_FUTURE_SECONDS))) {
            throw new WalletAuthenticationException("DPoP iat outside allowed clock window");
        }

        String ath = stringClaim(dpopClaims, "ath");
        String expectedAth = sha256Base64Url(rawAccessToken.getBytes(StandardCharsets.US_ASCII));
        if (ath == null || !MessageDigest.isEqual(
                expectedAth.getBytes(StandardCharsets.US_ASCII),
                ath.getBytes(StandardCharsets.US_ASCII))) {
            throw new WalletAuthenticationException("DPoP ath does not match access token");
        }

        String jti = dpopClaims.getJWTID();
        if (jti == null || jti.isBlank()) {
            throw new WalletAuthenticationException("DPoP proof missing jti");
        }
        recordSeenDpopJti(expectedJkt, jti.trim(), now);
    }

    private synchronized void recordSeenDpopJti(String jkt, String jti, Instant now) {
        seenDpopJtis.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        String cacheKey = jkt + ":" + jti;
        if (seenDpopJtis.containsKey(cacheKey)) {
            throw new WalletAuthenticationException("DPoP jti replay detected");
        }
        if (seenDpopJtis.size() >= maxSeenDpopJtis) {
            seenDpopJtis.entrySet().stream()
                    .min(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey)
                    .ifPresent(seenDpopJtis::remove);
        }
        seenDpopJtis.put(cacheKey, now.plusSeconds(MAX_IAT_PAST_SECONDS));
    }

    private static String extractRequiredCnfJkt(JWTClaimsSet claims) {
        try {
            Map<String, Object> cnf = claims.getJSONObjectClaim("cnf");
            if (cnf == null || !(cnf.get("jkt") instanceof String jkt) || jkt.isBlank()) {
                throw new WalletAuthenticationException("Access token missing cnf.jkt binding");
            }
            return jkt;
        } catch (ParseException ex) {
            throw new WalletAuthenticationException("Malformed cnf claim", ex);
        }
    }

    private static Set<String> extractRoles(JWTClaimsSet claims) {
        Set<String> roles = new LinkedHashSet<>();
        addRoleList(claims.getClaim("roles"), roles);
        addRoleList(claims.getClaim("authorities"), roles);
        Object single = claims.getClaim("role");
        if (single instanceof String s && !s.isBlank()) {
            roles.add(s.trim().toUpperCase(Locale.ROOT));
        }
        if (roles.isEmpty()) {
            String scope = stringClaim(claims, "scope");
            if (scope != null) {
                for (String token : scope.split("\\s+")) {
                    if (!token.isBlank()) {
                        roles.add(token.trim().toUpperCase(Locale.ROOT));
                    }
                }
            }
        }
        return roles;
    }

    private static void addRoleList(Object raw, Set<String> out) {
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !item.toString().isBlank()) {
                    out.add(item.toString().trim().toUpperCase(Locale.ROOT));
                }
            }
        }
    }

    private static void verifyWithPublicJwk(
            SignedJWT jwt,
            JWK jwk,
            JWSAlgorithm alg,
            String errorMessage) {
        assertPublicAsymmetricJwk(jwk, errorMessage);
        try {
            JWSVerifier verifier;
            if (JWSAlgorithm.ES256.equals(alg) && jwk instanceof ECKey ecKey) {
                verifier = new ECDSAVerifier(ecKey.toECPublicKey());
            } else if (JWSAlgorithm.RS256.equals(alg) && jwk instanceof RSAKey rsaKey) {
                verifier = new RSASSAVerifier(rsaKey.toRSAPublicKey());
            } else {
                throw new WalletAuthenticationException(
                        "JWS alg/key type mismatch (CWE-347 guard)");
            }
            if (!jwt.verify(verifier)) {
                throw new WalletAuthenticationException(errorMessage);
            }
        } catch (JOSEException ex) {
            throw new WalletAuthenticationException(errorMessage, ex);
        }
    }

    private static JWSAlgorithm assertAllowedAlg(JWSHeader header, String message) {
        JWSAlgorithm alg = header.getAlgorithm();
        if (alg == null || !ALLOWED_ALGS.contains(alg)) {
            throw new WalletAuthenticationException(message);
        }
        return alg;
    }

    private static void assertPublicAsymmetricJwk(JWK jwk, String message) {
        if (jwk == null || jwk.isPrivate() || (!(jwk instanceof ECKey) && !(jwk instanceof RSAKey))) {
            throw new WalletAuthenticationException(message);
        }
    }

    private static SignedJWT parseSignedJwt(String raw, String message) {
        try {
            return SignedJWT.parse(raw);
        } catch (ParseException ex) {
            throw new WalletAuthenticationException(message, ex);
        }
    }

    private static JWTClaimsSet extractClaims(SignedJWT jwt, String message) {
        try {
            return jwt.getJWTClaimsSet();
        } catch (ParseException ex) {
            throw new WalletAuthenticationException(message, ex);
        }
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        Object v = claims.getClaim(name);
        return v instanceof String s ? s : null;
    }

    private static String normalizeRequestHtu(HttpServletRequest request) {
        String rawScheme = request.getScheme();
        String rawHost = request.getServerName();
        if (rawScheme == null || rawScheme.isBlank() || rawHost == null || rawHost.isBlank()) {
            throw new WalletAuthenticationException("Invalid HTTP request target URI");
        }
        String scheme = rawScheme.toLowerCase(Locale.ROOT);
        String host = rawHost.toLowerCase(Locale.ROOT);
        int port = request.getServerPort();
        boolean includePort = port > 0
                && !("http".equals(scheme) && port == 80)
                && !("https".equals(scheme) && port == 443);
        StringBuilder sb = new StringBuilder().append(scheme).append("://").append(host);
        if (includePort) {
            sb.append(':').append(port);
        }
        sb.append(request.getRequestURI());
        return sb.toString();
    }

    private static String normalizeUriString(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) {
            return "";
        }
        try {
            URI parsed = URI.create(rawUri);
            if (parsed.getRawQuery() != null
                    || parsed.getRawFragment() != null
                    || parsed.getRawUserInfo() != null) {
                return "";
            }
            if (parsed.getScheme() == null || parsed.getHost() == null || parsed.getHost().isBlank()) {
                return "";
            }
            String scheme = parsed.getScheme().toLowerCase(Locale.ROOT);
            String host = parsed.getHost().toLowerCase(Locale.ROOT);
            int port = parsed.getPort();
            boolean includePort = port > 0
                    && !("http".equals(scheme) && port == 80)
                    && !("https".equals(scheme) && port == 443);
            StringBuilder sb = new StringBuilder().append(scheme).append("://").append(host);
            if (includePort) {
                sb.append(':').append(port);
            }
            String path = parsed.getRawPath();
            sb.append(path == null || path.isEmpty() ? "/" : path);
            return sb.toString();
        } catch (IllegalArgumentException | NullPointerException ex) {
            return "";
        }
    }

    private static String sha256Base64Url(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
