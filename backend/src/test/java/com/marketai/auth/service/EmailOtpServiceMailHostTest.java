package com.marketai.auth.service;

import com.marketai.auth.repository.EmailOtpRepository;
import com.marketai.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A blank spring.mail.host still produces a JavaMailSender bean; it must count as "no relay". */
class EmailOtpServiceMailHostTest {

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private EmailOtpService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mailSender);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(any())).thenReturn("hash");
        service = new EmailOtpService(mock(EmailOtpRepository.class), mock(UserRepository.class), encoder,
                provider, mock(SignupAllowlist.class));
        ReflectionTestUtils.setField(service, "expiryMinutes", 10L);
        ReflectionTestUtils.setField(service, "resendCooldownSeconds", 45L);
    }

    @Test
    void blankHostWithDevLoggingLogsTheCodeInsteadOfSending() {
        ReflectionTestUtils.setField(service, "mailHost", "");
        ReflectionTestUtils.setField(service, "devLogCode", true);

        assertThatCode(() -> service.requestOtp("someone@example.com")).doesNotThrowAnyException();
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void blankHostWithoutDevLoggingSaysMailIsNotConfigured() {
        ReflectionTestUtils.setField(service, "mailHost", " ");
        ReflectionTestUtils.setField(service, "devLogCode", false);

        assertThatThrownBy(() -> service.requestOtp("someone@example.com"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("isn't configured");
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void configuredHostSendsEvenWhenDevLoggingIsOn() {
        ReflectionTestUtils.setField(service, "mailHost", "smtp.example.com");
        ReflectionTestUtils.setField(service, "devLogCode", true);

        service.requestOtp("someone@example.com");
        verify(mailSender).send(any(SimpleMailMessage.class));
        assertThat(service).isNotNull();
    }
}
