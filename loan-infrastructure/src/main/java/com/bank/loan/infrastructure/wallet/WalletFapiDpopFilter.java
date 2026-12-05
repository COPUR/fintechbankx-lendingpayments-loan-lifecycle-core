package com.bank.loan.infrastructure.wallet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class WalletFapiDpopFilter extends OncePerRequestFilter {

    private static final long MAX_IAT_PAST_SECONDS = 300L;
    private static final long MAX_IAT_FUTURE_SECONDS = 60L;
    private static final long JTI_REPLAY_WINDOW_SECONDS = 360L;
    private static final int DEFAULT_MAX_JTI_CACHE_ENTRIES = 10_000;

    private final WalletAccessTokenVerifier tokenVerifier;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final int maxJtiCacheEntries;
    private final ConcurrentHashMap<String, Instant> seenJtiExpirations = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> jtiInsertionOrder = new ConcurrentLinkedQueue<>();

    public WalletFapiDpopFilter(
            WalletAccessTokenVerifier tokenVerifier,
            ObjectMapper objectMapper,
            Clock clock,
            AuthenticationEntryPoint authenticationEntryPoint) {
        this(tokenVerifier, objectMapper, clock, authenticationEntryPoint, DEFAULT_MAX_JTI_CACHE_ENTRIES);
    }

    public WalletFapiDpopFilter(
            WalletAccessTokenVerifier tokenVerifier,
            ObjectMapper objectMapper,
            Clock clock,
            AuthenticationEntryPoint authenticationEntryPoint,
            int maxJtiCacheEntries) {
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.authenticationEntryPoint = Objects.requireNonNull(
                authenticationEntryPoint, "authenticationEntryPoint must not be null");
        if (maxJtiCacheEntries < 1) {
            throw new IllegalArgumentException("maxJtiCacheEntries must be at least 1");
        }
        this.maxJtiCacheEntries = maxJtiCacheEntries;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return true;
        }
        return !(uri.startsWith("/api/v1/wallets")
                || uri.startsWith("/api/v1/cashback")
                || uri.startsWith("/api/v1/virtual-cards")
                || uri.startsWith("/api/v1/pos-payments"));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        try {
            Instant now = clock.instant();
            String authHeader = request.getHeader("Authorization");
            WalletAccessTokenClaims claims = tokenVerifier.verify(authHeader, now);
            String rawAccessToken = extractRawToken(authHeader);
            String dpopThumbprint = verifyDpopProof(request.getHeader("DPoP"), request, rawAccessToken, now);

            if (isDpopScheme(authHeader) && claims.dpopJkt().isEmpty()) {
                throw new WalletAuthenticationException("DPoP access token missing mandatory cnf.jkt binding");
            }
            if (claims.dpopJkt().isPresent()
                    && !MessageDigest.isEqual(
                            claims.dpopJkt().get().getBytes(StandardCharsets.UTF_8),
                            dpopThumbprint.getBytes(StandardCharsets.UTF_8))) {
                throw new WalletAuthenticationException("Access token cnf.jkt does not match DPoP proof key");
            }

            List<SimpleGrantedAuthority> authorities = claims.roles().stream()
                    .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role.toUpperCase(Locale.ROOT))
                    .map(SimpleGrantedAuthority::new)
                    .toList();

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(claims.subject(), null, authorities);
            SecurityContextHolder.getContext().setAuthentication(authentication);

            filterChain.doFilter(request, response);
        } catch (AuthenticationException ex) {
            SecurityContextHolder.clearContext();
            authenticationEntryPoint.commence(request, response, ex);
        }
    }

    private String verifyDpopProof(
            String dpopHeader,
            HttpServletRequest request,
            String rawAccessToken,
            Instant now
    ) {
        if (dpopHeader == null || dpopHeader.isBlank()) {
            throw new WalletAuthenticationException("Missing DPoP proof header");
        }
        String[] parts = dpopHeader.trim().split("\\.");
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw new WalletAuthenticationException("Malformed DPoP proof JWT");
        }

        JsonNode header = decodeJson(parts[0], "DPoP header");
        if (!"dpop+jwt".equals(text(header, "typ"))) {
            throw new WalletAuthenticationException("DPoP header typ must be dpop+jwt");
        }

        String alg = text(header, "alg");
        JsonNode jwk = header.get("jwk");
        if (jwk == null || !jwk.isObject()) {
            throw new WalletAuthenticationException("DPoP header missing jwk");
        }

        verifyDpopSignature(alg, jwk, parts[0] + "." + parts[1], parts[2]);

        JsonNode payload = decodeJson(parts[1], "DPoP claims");
        String jti = text(payload, "jti");
        if (jti == null || jti.isBlank()) {
            throw new WalletAuthenticationException("DPoP proof missing jti");
        }
        String htm = text(payload, "htm");
        if (htm == null || !htm.equalsIgnoreCase(request.getMethod())) {
            throw new WalletAuthenticationException("DPoP htm does not match HTTP method");
        }

        String htu = text(payload, "htu");
        String expectedHtu = ServletUriComponentsBuilder.fromRequest(request)
                .replaceQuery(null)
                .fragment(null)
                .build()
                .toUriString();
        if (htu == null || !normalizeUri(htu).equals(normalizeUri(expectedHtu))) {
            throw new WalletAuthenticationException("DPoP htu does not match target URI");
        }

        JsonNode iatNode = payload.get("iat");
        if (iatNode == null || !iatNode.canConvertToLong()) {
            throw new WalletAuthenticationException("DPoP proof missing iat");
        }
        long iat = iatNode.asLong();
        long epoch = now.getEpochSecond();
        if (iat < epoch - MAX_IAT_PAST_SECONDS || iat > epoch + MAX_IAT_FUTURE_SECONDS) {
            throw new WalletAuthenticationException("DPoP proof iat outside acceptable clock skew");
        }

        String ath = text(payload, "ath");
        if (ath == null || ath.isBlank()) {
            throw new WalletAuthenticationException("DPoP proof missing ath claim");
        }
        String expectedAth = computeAccessTokenHash(rawAccessToken);
        if (!MessageDigest.isEqual(
                ath.getBytes(StandardCharsets.US_ASCII),
                expectedAth.getBytes(StandardCharsets.US_ASCII))) {
            throw new WalletAuthenticationException("DPoP ath does not match access token");
        }

        recordUniqueJti(jti, now);
        return computeJwkThumbprint(jwk);
    }

    private void recordUniqueJti(String jti, Instant now) {
        if (seenJtiExpirations.size() >= maxJtiCacheEntries) {
            pruneExpiredAndEvictOldestJtis(now);
        }
        Instant replayExpiry = now.plusSeconds(JTI_REPLAY_WINDOW_SECONDS);
        AtomicBoolean replayed = new AtomicBoolean(false);
        seenJtiExpirations.compute(jti, (ignored, existingExpiry) -> {
            if (existingExpiry != null && existingExpiry.isAfter(now)) {
                replayed.set(true);
                return existingExpiry;
            }
            jtiInsertionOrder.offer(jti);
            return replayExpiry;
        });
        if (replayed.get()) {
            throw new WalletAuthenticationException("DPoP proof jti replay detected");
        }
    }

    private void pruneExpiredAndEvictOldestJtis(Instant now) {
        seenJtiExpirations.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        while (seenJtiExpirations.size() >= maxJtiCacheEntries) {
            String oldest = jtiInsertionOrder.poll();
            if (oldest == null) {
                break;
            }
            seenJtiExpirations.remove(oldest);
        }
    }

    private static boolean isDpopScheme(String authHeader) {
        return authHeader != null && authHeader.regionMatches(true, 0, "DPoP ", 0, 5);
    }

    private static String extractRawToken(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            throw new WalletAuthenticationException("Missing Authorization header");
        }
        String trimmed = authHeader.trim();
        if (trimmed.regionMatches(true, 0, "DPoP ", 0, 5)) {
            return trimmed.substring(5).trim();
        }
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        throw new WalletAuthenticationException("Unsupported Authorization scheme");
    }

    private static String computeAccessTokenHash(String rawAccessToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawAccessToken.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Failed to hash access token for ath check", ex);
        }
    }

    private void verifyDpopSignature(String alg, JsonNode jwk, String signingInput, String signatureB64) {
        try {
            String kty = text(jwk, "kty");
            PublicKey publicKey;
            String jcaAlg;
            if ("ES256".equals(alg) && "EC".equals(kty) && "P-256".equals(text(jwk, "crv"))) {
                byte[] xBytes = Base64.getUrlDecoder().decode(requireText(jwk, "x"));
                byte[] yBytes = Base64.getUrlDecoder().decode(requireText(jwk, "y"));
                AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                params.init(new ECGenParameterSpec("secp256r1"));
                ECParameterSpec spec = params.getParameterSpec(ECParameterSpec.class);
                ECPoint point = new ECPoint(new BigInteger(1, xBytes), new BigInteger(1, yBytes));
                publicKey = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
                jcaAlg = "SHA256withECDSAinP1363Format";
            } else if ("RS256".equals(alg) && "RSA".equals(kty)) {
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(requireText(jwk, "n")));
                BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(requireText(jwk, "e")));
                publicKey = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
                jcaAlg = "SHA256withRSA";
            } else {
                throw new WalletAuthenticationException("Unsupported DPoP alg/kty combination");
            }

            byte[] signatureBytes = Base64.getUrlDecoder().decode(signatureB64);
            Signature signature = Signature.getInstance(jcaAlg);
            signature.initVerify(publicKey);
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(signatureBytes)) {
                throw new WalletAuthenticationException("Invalid DPoP proof signature");
            }
        } catch (WalletAuthenticationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Failed to verify DPoP proof signature", ex);
        }
    }

    private String computeJwkThumbprint(JsonNode jwk) {
        try {
            String kty = requireText(jwk, "kty");
            String canonical;
            if ("EC".equals(kty)) {
                canonical = String.format(
                        "{\"crv\":\"%s\",\"kty\":\"EC\",\"x\":\"%s\",\"y\":\"%s\"}",
                        requireText(jwk, "crv"),
                        requireText(jwk, "x"),
                        requireText(jwk, "y"));
            } else if ("RSA".equals(kty)) {
                canonical = String.format(
                        "{\"e\":\"%s\",\"kty\":\"RSA\",\"n\":\"%s\"}",
                        requireText(jwk, "e"),
                        requireText(jwk, "n"));
            } else {
                throw new WalletAuthenticationException("Unsupported JWK kty: " + kty);
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (WalletAuthenticationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Failed to compute JWK thumbprint", ex);
        }
    }

    private JsonNode decodeJson(String base64Url, String label) {
        try {
            return objectMapper.readTree(Base64.getUrlDecoder().decode(base64Url));
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Invalid " + label, ex);
        }
    }

    private static String normalizeUri(String rawUri) {
        try {
            URI parsed = URI.create(rawUri).normalize();
            return new URI(
                    parsed.getScheme(),
                    null,
                    parsed.getHost(),
                    parsed.getPort(),
                    parsed.getPath(),
                    null,
                    null).toString();
        } catch (Exception ex) {
            throw new WalletAuthenticationException("Invalid DPoP htu URI", ex);
        }
    }

    private static String requireText(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            throw new WalletAuthenticationException("Missing required JWK field: " + field);
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child != null && child.isTextual() ? child.asText() : null;
    }
}
