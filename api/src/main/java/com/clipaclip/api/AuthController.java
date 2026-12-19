package com.clipaclip.api;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AccessTokenService accessTokenService;
    private final ApiRateLimiter rateLimiter;
    @Value("${clipaclip.auth.verify-limit:5}")
    private int verifyLimit = 5;

    public AuthController(AccessTokenService accessTokenService, ApiRateLimiter rateLimiter) {
        this.accessTokenService = accessTokenService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/verify")
    public ResponseEntity<?> verify(
            @RequestBody(required = false) VerifyRequest request,
            HttpServletRequest httpRequest) {
        if (!rateLimiter.allow(
                "auth:" + httpRequest.getRemoteAddr(), verifyLimit, Duration.ofMinutes(1))) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many access-code attempts. Try again in a minute."));
        }
        String code = request == null ? null : request.code();
        String token = accessTokenService.issueToken(code);
        if (token == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new VerifyResponse(false, null));
        }
        ResponseCookie cookie = ResponseCookie.from("clipaclip-token", token)
                .httpOnly(true)
                .secure(httpRequest.isSecure())
                .sameSite("Lax")
                .path("/api")
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(new VerifyResponse(true, token));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @RequestHeader(name = "X-Access-Token", required = false) String headerToken,
            HttpServletRequest request) {
        String token = headerToken;
        if (token == null && request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if ("clipaclip-token".equals(cookie.getName())) {
                    token = cookie.getValue();
                    break;
                }
            }
        }
        accessTokenService.revokeToken(token);
        ResponseCookie expiredCookie = ResponseCookie.from("clipaclip-token", "")
                .httpOnly(true)
                .secure(request.isSecure())
                .sameSite("Lax")
                .path("/api")
                .maxAge(0)
                .build();
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, expiredCookie.toString())
                .build();
    }

    public record VerifyRequest(String code) {}

    public record VerifyResponse(boolean valid, String token) {}
}
