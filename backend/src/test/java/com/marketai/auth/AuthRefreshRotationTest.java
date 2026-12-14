package com.marketai.auth;

import com.marketai.auth.dto.AuthResponse;
import com.marketai.auth.dto.RefreshTokenRequest;
import com.marketai.auth.entity.RefreshToken;
import com.marketai.auth.entity.Role;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.RefreshTokenRepository;
import com.marketai.auth.repository.RoleRepository;
import com.marketai.auth.repository.UserRepository;
import com.marketai.auth.service.AuthService;
import com.marketai.auth.service.EmailOtpService;
import com.marketai.auth.service.SignupAllowlist;
import com.marketai.auth.security.JwtService;
import com.marketai.auth.security.RefreshTokenHasher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AuthService.class, AuthRefreshRotationTest.Cfg.class})
class AuthRefreshRotationTest {

    @org.springframework.boot.test.context.TestConfiguration
    static class Cfg {
        @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(4); }
    }

    @MockitoBean JwtService jwtService;
    @MockitoBean AuthenticationManager authManager;
    @MockitoBean EmailOtpService otpService;
    @MockitoBean SignupAllowlist allowlist;

    @Autowired AuthService authService;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired RefreshTokenRepository refreshTokens;

    private String rawToken;

    @BeforeEach
    void setUp() {
        refreshTokens.deleteAll();
        users.deleteAll();
        when(jwtService.generateToken(any())).thenReturn("new-jwt-access-token");

        Role role = roles.findByName(Role.RoleName.ROLE_USER)
            .orElseGet(() -> roles.save(new Role(Role.RoleName.ROLE_USER)));
        User u = users.save(User.builder()
            .name("User")
            .email("refresh-test@example.com")
            .password("encoded")
            .roles(Set.of(role))
            .build());
        rawToken = "raw-refresh-token-123";
        refreshTokens.save(RefreshToken.builder()
            .token(RefreshTokenHasher.hash(rawToken))
            .user(u)
            .expiresAt(Instant.now().plusSeconds(3600))
            .revoked(false)
            .build());
    }

    @Test
    void rotatedRefreshTokenCannotBeReusedAndConcurrentRefreshAllowsOnlyOneWinner() throws Exception {
        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(rawToken);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> attempt = () -> {
                try {
                    AuthResponse res = authService.refreshToken(req);
                    return res.getAccessToken() != null && res.getRefreshToken() != null;
                } catch (ResponseStatusException e) {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    return false;
                }
            };
            Future<Boolean> f1 = pool.submit(attempt);
            Future<Boolean> f2 = pool.submit(attempt);
            int successes = (f1.get() ? 1 : 0) + (f2.get() ? 1 : 0);
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // Subsequent reuse must also fail with 401.
        assertThatThrownBy(() -> authService.refreshToken(req))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }
}
