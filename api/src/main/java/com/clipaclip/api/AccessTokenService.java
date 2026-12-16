package com.clipaclip.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class AccessTokenService {
    private final byte[] accessCode;
    private final Set<String> validTokens = ConcurrentHashMap.newKeySet();

    public AccessTokenService(
            @Value("${clipaclip.access-code:CLIP2026}") String accessCode) {
        this.accessCode = accessCode.getBytes(StandardCharsets.UTF_8);
    }

    public String issueToken(String suppliedCode) {
        if (suppliedCode == null
                || !MessageDigest.isEqual(
                        accessCode, suppliedCode.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }

        String token = UUID.randomUUID().toString();
        validTokens.add(token);
        return token;
    }

    public boolean isValid(String token) {
        return token != null && validTokens.contains(token);
    }

    public void revokeToken(String token) {
        if (token != null) {
            validTokens.remove(token);
        }
    }
}
