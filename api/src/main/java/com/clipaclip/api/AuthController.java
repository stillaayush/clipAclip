package com.clipaclip.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AccessTokenService accessTokenService;

    public AuthController(AccessTokenService accessTokenService) {
        this.accessTokenService = accessTokenService;
    }

    @PostMapping("/verify")
    public ResponseEntity<VerifyResponse> verify(@RequestBody(required = false) VerifyRequest request) {
        String code = request == null ? null : request.code();
        String token = accessTokenService.issueToken(code);
        if (token == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new VerifyResponse(false, null));
        }
        return ResponseEntity.ok(new VerifyResponse(true, token));
    }

    public record VerifyRequest(String code) {}

    public record VerifyResponse(boolean valid, String token) {}
}
