package com.climatewallah.identity;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;

@Component
final class Tokens {
    private final byte[] key;
    private static final SecureRandom RNG = new SecureRandom();

    Tokens(@Value("${cw.identity.secret}") String secret) {
        key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) throw new IllegalArgumentException("Identity signing key too short");
    }

    static String random() {
        byte[] bytes = new byte[32];
        RNG.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    String issue(Document session, Instant now, Instant end) throws JOSEException {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .subject(session.getString("uid")).claim("role", session.getString("role"))
                .claim("sid", session.getString("_id")).claim("type", "access")
                .issueTime(Date.from(now)).expirationTime(Date.from(end)).build());
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    JWTClaimsSet verify(String token, Instant now) {
        try {
            var jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(key))) return null;
            var c = jwt.getJWTClaimsSet();
            if (!"access".equals(c.getStringClaim("type")) || !c.getExpirationTime().toInstant().isAfter(now)
                    || c.getIssueTime().toInstant().isAfter(now) || c.getSubject().isBlank()
                    || c.getStringClaim("sid").isBlank() || c.getStringClaim("role").isBlank()) return null;
            return c;
        } catch (Exception invalid) {
            return null;
        }
    }
}
