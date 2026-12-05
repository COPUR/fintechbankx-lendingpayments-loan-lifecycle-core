package com.bank.loan.infrastructure.mcp;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Trusted asymmetric public JWK store (RSA / EC only) for LEND MCP JWT verification.
 */
@Component
public class LendMcpAuthJwkRegistry {

    private final List<JWK> trustedKeys = new CopyOnWriteArrayList<>();

    public LendMcpAuthJwkRegistry(
            ObjectProvider<RSAPublicKey> rsaPublicKeyProvider,
            ObjectProvider<ECPublicKey> ecPublicKeyProvider) {
        this(rsaPublicKeyProvider, ecPublicKeyProvider, List.of());
    }

    @Autowired
    public LendMcpAuthJwkRegistry(
            ObjectProvider<RSAPublicKey> rsaPublicKeyProvider,
            ObjectProvider<ECPublicKey> ecPublicKeyProvider,
            List<JWK> configuredJwks) {
        if (configuredJwks != null && !configuredJwks.isEmpty()) {
            configuredJwks.forEach(this::registerPublicKey);
            return;
        }
        RSAPublicKey rsa = rsaPublicKeyProvider.getIfAvailable();
        if (rsa != null) {
            trustedKeys.add(new RSAKey.Builder(rsa).build());
        }
        ECPublicKey ec = ecPublicKeyProvider.getIfAvailable();
        if (ec != null) {
            trustedKeys.add(new ECKey.Builder(com.nimbusds.jose.jwk.Curve.P_256, ec).build());
        }
    }

    public void registerPublicKey(JWK jwk) {
        if (jwk == null || jwk.isPrivate() || (!(jwk instanceof ECKey) && !(jwk instanceof RSAKey))) {
            throw new IllegalArgumentException("Trusted JWK must be a public EC or RSA key");
        }
        trustedKeys.add(jwk);
    }

    public void clear() {
        trustedKeys.clear();
    }

    public List<JWK> findCandidates(String kid) {
        if (kid != null && !kid.isBlank()) {
            return trustedKeys.stream()
                    .filter(k -> kid.equals(k.getKeyID()))
                    .toList();
        }
        return List.copyOf(trustedKeys);
    }
}
