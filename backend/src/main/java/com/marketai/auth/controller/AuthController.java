package com.marketai.auth.controller;

import com.marketai.auth.dto.AuthResponse;
import com.marketai.auth.dto.LoginRequest;
import com.marketai.auth.dto.RefreshTokenRequest;
import com.marketai.auth.dto.RegisterRequest;
import com.marketai.auth.dto.RequestOtpRequest;
import com.marketai.auth.dto.VerifyOtpRequest;
import com.marketai.auth.dto.VerifyOtpResponse;
import com.marketai.admin.net.ClientIpResolver;
import com.marketai.auth.security.AuthThrottle;
import com.marketai.auth.security.AuthThrottle.Action;
import com.marketai.auth.service.AuthService;
import com.marketai.auth.service.EmailOtpService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Registration, login, and token management")
public class AuthController {

    private final AuthService authService;
    private final EmailOtpService emailOtpService;
    private final com.marketai.auth.service.AccountDeletionService accountDeletion;
    private final AuthThrottle throttle;
    private final ClientIpResolver clientIp;

    @PostMapping("/register/otp/request")
    @Operation(summary = "Send a 6-digit verification code to an email address before registering")
    public ResponseEntity<Void> requestRegistrationOtp(@Valid @RequestBody RequestOtpRequest request,
                                                       HttpServletRequest http) {
        throttle.checkAddress(Action.OTP_REQUEST, ip(http));
        emailOtpService.requestOtp(request.getEmail());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/register/otp/verify")
    @Operation(summary = "Verify a registration code and receive the token /register requires")
    public ResponseEntity<VerifyOtpResponse> verifyRegistrationOtp(@Valid @RequestBody VerifyOtpRequest request,
                                                                   HttpServletRequest http) {
        throttle.checkAddress(Action.OTP_VERIFY, ip(http));
        String token = emailOtpService.verifyOtp(request.getEmail(), request.getCode());
        return ResponseEntity.ok(new VerifyOtpResponse(token));
    }

    @PostMapping("/register")
    @Operation(summary = "Register a new user (requires a verified-email token from /register/otp/verify)")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        throttle.checkAddress(Action.REGISTER, ip(http));
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    @PostMapping("/login")
    @Operation(summary = "Login with email and password")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        throttle.checkAddress(Action.LOGIN, ip(http));
        throttle.checkAccount(request.getEmail());
        AuthResponse response;
        try {
            response = authService.login(request);
        } catch (AuthenticationException e) {
            throttle.recordLoginFailure(request.getEmail());
            throw e;
        }
        throttle.recordLoginSuccess(request.getEmail());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh access token")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody RefreshTokenRequest request, HttpServletRequest http) {
        throttle.checkAddress(Action.REFRESH, ip(http));
        return ResponseEntity.ok(authService.refreshToken(request));
    }

    public record DeleteAccountRequest(@jakarta.validation.constraints.NotBlank String password) {}

    @DeleteMapping("/account")
    @Operation(summary = "Permanently delete the signed-in account and all its data")
    public ResponseEntity<Void> deleteAccount(@AuthenticationPrincipal UserDetails userDetails,
                                              @Valid @RequestBody DeleteAccountRequest body) {
        accountDeletion.delete(userDetails.getUsername(), body.password());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    @Operation(summary = "Logout and revoke refresh tokens")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal UserDetails userDetails) {
        // Expired/missing access token leaves no principal; logout is still a success for the client.
        if (userDetails != null) {
            authService.logout(userDetails.getUsername());
        }
        return ResponseEntity.noContent().build();
    }

    private String ip(HttpServletRequest http) {
        return clientIp.resolve(http).orElse("unknown");
    }
}
