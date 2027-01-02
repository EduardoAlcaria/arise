package com.automationcenter.controller;

import com.automationcenter.dto.auth.AuthResponse;
import com.automationcenter.dto.auth.LoginRequest;
import com.automationcenter.dto.auth.RegisterRequest;
import com.automationcenter.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /** Lets the login page hide the sign-up link once registration is closed. */
    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return Map.of("registrationOpen", authService.isRegistrationOpen());
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@RequestBody @Valid RegisterRequest request) {
        return ResponseEntity.ok(authService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@RequestBody @Valid LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }
}
