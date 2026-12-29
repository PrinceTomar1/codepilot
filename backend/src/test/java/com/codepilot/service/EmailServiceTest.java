package com.codepilot.service;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** With MAIL_ENABLED=false nothing may be attempted: no SMTP connection, no SendGrid call. */
class EmailServiceTest {

    @Test
    void disabledMailSendsNothingAndReportsFailure() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        WebClient sendgrid = mock(WebClient.class);
        EmailService service = new EmailService(mailSender, sendgrid);
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "provider", "smtp");
        ReflectionTestUtils.setField(service, "frontendUrl", "https://app.example.com");
        ReflectionTestUtils.setField(service, "fromAddress", "no-reply@example.com");

        assertThat(service.isEnabled()).isFalse();
        assertThat(service.sendVerificationEmail("a@example.com", "token", "123456")).isFalse();
        assertThat(service.sendLoginCodeEmail("a@example.com", "123456")).isFalse();
        verifyNoInteractions(mailSender, sendgrid);
    }

    @Test
    void enabledByDefault() {
        EmailService service = new EmailService(mock(JavaMailSender.class), mock(WebClient.class));
        assertThat(service.isEnabled()).isTrue();
    }
}
