package com.codepilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class EmailServiceTest {

    private static EmailService service(JavaMailSender mailSender, WebClient sendgrid, WebClient brevo) {
        EmailService service = new EmailService(mailSender, sendgrid, brevo);
        ReflectionTestUtils.setField(service, "frontendUrl", "https://app.example.com");
        ReflectionTestUtils.setField(service, "fromAddress", "no-reply@example.com");
        return service;
    }

    /** With MAIL_ENABLED=false nothing may be attempted: no SMTP connection, no HTTP API call. */
    @Test
    void disabledMailSendsNothingAndReportsFailure() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        WebClient sendgrid = mock(WebClient.class);
        WebClient brevo = mock(WebClient.class);
        EmailService service = service(mailSender, sendgrid, brevo);
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "provider", "brevo");

        assertThat(service.isEnabled()).isFalse();
        assertThat(service.sendVerificationEmail("a@example.com", "token", "123456")).isFalse();
        assertThat(service.sendLoginCodeEmail("a@example.com", "123456")).isFalse();
        verifyNoInteractions(mailSender, sendgrid, brevo);
    }

    @Test
    void enabledByDefault() {
        EmailService service = service(mock(JavaMailSender.class), mock(WebClient.class), mock(WebClient.class));
        assertThat(service.isEnabled()).isTrue();
    }

    /** Drives the real WebClient against a local server standing in for api.brevo.com. */
    @Test
    void brevoSendsTheTransactionalEmailRequestBrevoExpects() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> apiKey = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            apiKey.set(exchange.getRequestHeaders().getFirst("api-key"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] reply = "{\"messageId\":\"<id@smtp-relay.mailin.fr>\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        server.start();
        try {
            WebClient brevo = WebClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
            JavaMailSender mailSender = mock(JavaMailSender.class);
            EmailService service = service(mailSender, mock(WebClient.class), brevo);
            ReflectionTestUtils.setField(service, "provider", "brevo");
            ReflectionTestUtils.setField(service, "brevoApiKey", "xkeysib-test");
            ReflectionTestUtils.setField(service, "brevoSenderEmail", "codepilot@example.com");
            ReflectionTestUtils.setField(service, "brevoSenderName", "CodePilot");

            boolean sent = service.sendLoginCodeEmail("dev@example.com", "654321");

            assertThat(sent).isTrue();
            assertThat(path.get()).isEqualTo("/v3/smtp/email");
            assertThat(apiKey.get()).isEqualTo("xkeysib-test");
            JsonNode json = new ObjectMapper().readTree(body.get());
            assertThat(json.at("/sender/email").asText()).isEqualTo("codepilot@example.com");
            assertThat(json.at("/sender/name").asText()).isEqualTo("CodePilot");
            assertThat(json.at("/to/0/email").asText()).isEqualTo("dev@example.com");
            assertThat(json.get("htmlContent").asText()).contains("654321");
            assertThat(json.get("textContent").asText()).contains("654321");
            verifyNoInteractions(mailSender);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void brevoWithoutAKeyOrSenderFailsWithoutCallingOut() {
        WebClient brevo = mock(WebClient.class);
        EmailService service = service(mock(JavaMailSender.class), mock(WebClient.class), brevo);
        ReflectionTestUtils.setField(service, "provider", "brevo");
        ReflectionTestUtils.setField(service, "brevoApiKey", "");
        ReflectionTestUtils.setField(service, "brevoSenderEmail", "");

        assertThat(service.sendVerificationEmail("a@example.com", "t", "123456")).isFalse();
        verifyNoInteractions(brevo);
    }
}
