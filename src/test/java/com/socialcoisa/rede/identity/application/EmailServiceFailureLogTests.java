package com.socialcoisa.rede.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.thymeleaf.TemplateEngine;

import com.socialcoisa.rede.ops.application.port.out.EmailLogRepository;
import com.socialcoisa.rede.ops.domain.EmailLog;
import com.socialcoisa.rede.ops.domain.EmailLogStatus;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

/**
 * Quando o SMTP recusa, o motivo tem de chegar ao {@code email_log}.
 *
 * O envio de reset/confirmação é melhor esforço e a resposta ao pedido é neutra, então o painel de
 * e-mails é o único lugar onde a falha aparece. O JavaMail põe o motivo de verdade na CAUSA
 * ("Authentication failed"), não na mensagem de topo — se só a mensagem for gravada, o painel mostra
 * "Mail server connection failed" sem dizer o que corrigir.
 */
class EmailServiceFailureLogTests {

	@Test
	void resetEmailFailureIsReturnedAndItsCauseIsLogged() {
		JavaMailSender sender = mock(JavaMailSender.class);
		when(sender.createMimeMessage()).thenThrow(
			new MailSendException("Mail server connection failed",
				new IllegalStateException("535 5.7.8 Authentication failed")));
		EmailLogRepository logs = mock(EmailLogRepository.class);
		EmailService email = new EmailService(sender, mock(TemplateEngine.class), "https://app.test",
			"https://api.test", "suporte@test.com", logs);

		assertThat(email.sendPasswordResetEmail("pessoa@test.com", "Pessoa", "tok")).isFalse();

		EmailLog logged = onlySaved(logs);
		assertThat(logged.kind()).isEqualTo("PASSWORD_RESET");
		assertThat(logged.status()).isEqualTo(EmailLogStatus.FAILED);
		assertThat(logged.error())
			.contains("Mail server connection failed")
			.contains("535 5.7.8 Authentication failed");
	}

	@Test
	void resetEmailThatGoesOutIsLoggedAsSent() {
		JavaMailSender sender = mock(JavaMailSender.class);
		when(sender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
		TemplateEngine templates = mock(TemplateEngine.class);
		when(templates.process(org.mockito.ArgumentMatchers.eq("password-reset"),
			org.mockito.ArgumentMatchers.any())).thenReturn("<p>redefinir</p>");
		EmailLogRepository logs = mock(EmailLogRepository.class);
		EmailService email = new EmailService(sender, templates, "https://app.test",
			"https://api.test", "suporte@test.com", logs);

		assertThat(email.sendPasswordResetEmail("pessoa@test.com", "Pessoa", "tok")).isTrue();

		EmailLog logged = onlySaved(logs);
		assertThat(logged.status()).isEqualTo(EmailLogStatus.SENT);
		assertThat(logged.error()).isEmpty();
	}

	@Test
	void verificationFailureIsLoggedWithTheRootCause() {
		JavaMailSender sender = mock(JavaMailSender.class);
		when(sender.createMimeMessage()).thenThrow(new MailSendException("Could not connect to SMTP host",
			new java.net.ConnectException("Connection timed out")));
		EmailLogRepository logs = mock(EmailLogRepository.class);
		EmailService email = new EmailService(sender, mock(TemplateEngine.class), "https://app.test",
			"https://api.test", "suporte@test.com", logs);

		assertThat(email.sendVerificationEmail("pessoa@test.com", "Pessoa", "tok")).isFalse();

		EmailLog logged = onlySaved(logs);
		assertThat(logged.error()).contains("Connection timed out");
	}

	private static EmailLog onlySaved(EmailLogRepository logs) {
		ArgumentCaptor<EmailLog> saved = ArgumentCaptor.forClass(EmailLog.class);
		verify(logs).save(saved.capture());
		return saved.getValue();
	}
}
