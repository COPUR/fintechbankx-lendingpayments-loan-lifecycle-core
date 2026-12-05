package com.bank.loan.infrastructure.compliance;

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
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class CreditFapiDpopFilter extends OncePerRequestFilter {

    private static final long MAX_IAT_PAST_SECONDS = 300L;
    private static final long MAX_IAT_FUTURE_SECONDS = 60L;

    private final FailClosedRsaJwtVerifier tokenVerifier;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final Map<String, Long> seenJtis = new ConcurrentHashMap<>();

    public CreditFapiDpopFilter(
            FailClosedRsaJwtVerifier tokenVerifier,
            ObjectMapper objectMapper,
            Clock clock,
            AuthenticationEntryPoint authenticationEntryPoint
    ) {
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.authenticationEntryPoint = Objects.requireNonNull(
                authenticationEntryPoint, "authenticationEntryPoint must not be null");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return true;
        }
        return !uri.startsWith("/api/v1/credit-compliance") && !uri.startsWith("/api/v1/underwriting");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            Instant now = clock.instant();
            ComplianceAccessTokenClaims claims = tokenVerifier.verify(request.getHeader("Authorization"), now);
            String dpopThumbprint = verifyDpopProof(request.getHeader("DPoP"), request, now);

            if (claims.dpopJkt().isPresent() && !claims.dpopJkt().get().equals(dpopThumbprint)) {
                throw new ComplianceAuthenticationException("Access token cnf.jkt does not match DPoP proof key");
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

    private String verifyDpopProof(String dpopHeader, HttpServletRequest request, Instant now) {
        if (dpopHeader == null || dpopHeader.isBlank()) {
            throw new ComplianceAuthenticationException("Missing DPoP proof header");
        }
        String[] parts = dpopHeader.trim().split("\\.");
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw new ComplianceAuthenticationException("Malformed DPoP proof JWT");
        }

        JsonNode header = decodeJson(parts[0], "DPoP header");
        if (!"dpop+jwt".equals(text(header, "typ"))) {
            throw new ComplianceAuthenticationException("DPoP header typ must be dpop+jwt");
        }

        String alg = text(header, "alg");
        JsonNode jwk = header.get("jwk");
        if (jwk == null || !jwk.isObject()) {
            throw new ComplianceAuthenticationException("DPoP header missing jwk");
        }

        verifyDpopSignature(alg, jwk, parts[0] + "." + parts[1], parts[2]);

        JsonNode payload = decodeJson(parts[1], "DPoP claims");
        String jti = text(payload, "jti");
        if (jti == null || jti.isBlank()) {
            throw new ComplianceAuthenticationException("DPoP proof missing jti");
        }

        String htm = text(payload, "htm");
        if (htm == null || !htm.equalsIgnoreCase(request.getMethod())) {
            throw new ComplianceAuthenticationException("DPoP htm does not match HTTP method");
        }

        String htu = text(payload, "htu");
        String expectedHtu = ServletUriComponentsBuilder.fromRequest(request)
                .replaceQuery(null)
                .fragment(null)
                .build()
                .toUriString();
        if (htu == null || !normalizeUri(htu).equals(normalizeUri(expectedHtu))) {
            throw new ComplianceAuthenticationException("DPoP htu does not match target URI");
        }

        JsonNode iatNode = payload.get("iat");
        if (iatNode == null || !iatNode.canConvertToLong()) {
            throw new ComplianceAuthenticationException("DPoP proof missing iat");
        }
        long iat = iatNode.asLong();
        long epoch = now.getEpochSecond();
        if (iat < epoch - MAX_IAT_PAST_SECONDS || iat > epoch + MAX_IAT_FUTURE_SECONDS) {
            throw new ComplianceAuthenticationException("DPoP proof iat outside acceptable clock skew");
        }

        seenJtis.entrySet().removeIf(entry -> entry.getValue() < epoch - MAX_IAT_PAST_SECONDS);
        if (seenJtis.putIfAbsent(jti, epoch) != null) {
            throw new ComplianceAuthenticationException("DPoP proof jti replay detected");
        }

        return computeJwkThumbprint(jwk);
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
                throw new ComplianceAuthenticationException("Unsupported DPoP alg/kty combination");
            }

            byte[] signatureBytes = Base64.getUrlDecoder().decode(signatureB64);
            Signature signature = Signature.getInstance(jcaAlg);
            signature.initVerify(publicKey);
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(signatureBytes)) {
                throw new ComplianceAuthenticationException("Invalid DPoP proof signature");
            }
        } catch (ComplianceAuthenticationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ComplianceAuthenticationException("Failed to verify DPoP proof signature", ex);
        }
    }

    private static String computeJwkThumbprint(JsonNode jwk) {
        try {
            String kty = requireText(jwk, "kty");
            String canonicalJson;
            if ("EC".equals(kty)) {
                canonicalJson = String.format(
                        "{\"crv\":\"%s\",\"kty\":\"EC\",\"x\":\"%s\",\"y\":\"%s\"}",
                        requireText(jwk, "crv"),
                        requireText(jwk, "x"),
                        requireText(jwk, "y"));
            } else if ("RSA".equals(kty)) {
                canonicalJson = String.format(
                        "{\"e\":\"%s\",\"kty\":\"RSA\",\"n\":\"%s\"}",
                        requireText(jwk, "e"),
                        requireText(jwk, "n"));
            } else {
                throw new ComplianceAuthenticationException("Unsupported DPoP JWK kty: " + kty);
            }
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (ComplianceAuthenticationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ComplianceAuthenticationException("Failed to compute DPoP JWK thumbprint", ex);
        }
    }

    private JsonNode decodeJson(String base64Url, String label) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(base64Url);
            return objectMapper.readTree(decoded);
        } catch (Exception ex) {
            throw new ComplianceAuthenticationException("Invalid " + label, ex);
        }
    }

    private static String normalizeUri(String raw) {
        URI uri = URI.create(raw.trim());
        int port = uri.getPort();
        boolean defaultPort = ("http".equalsIgnoreCase(uri.getScheme()) && port == 80)
                || ("https".equalsIgnoreCase(uri.getScheme()) && port == 443);
        String authority = defaultPort || port < 0 ? uri.getHost() : uri.getHost() + ":" + port;
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + authority.toLowerCase(Locale.ROOT) + uri.getRawPath();
    }

    private static String requireText(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            throw new ComplianceAuthenticationException("DPoP JWK missing field: " + field);
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child != null && child.isTextual() ? child.asText() : null;
    }
}
