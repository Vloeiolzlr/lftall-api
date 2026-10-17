package com.lftall.common.mail;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import jakarta.mail.MessagingException;

/**
 * 이메일 보내기 (SMTP, 2026-10-12 결정 #35). 로컬은 compose.yaml 의 Mailpit (http://localhost:8025 에서 확인).
 * 운영 발송 서비스(SES · Resend 등)는 MAIL_HOST · MAIL_PORT · MAIL_USERNAME · MAIL_PASSWORD 만 바꿈.
 * lftall.mail.enabled=false 면 보낸 척 기록만 (테스트)
 */
@Component
public class Mailer {

	private static final Logger log = LoggerFactory.getLogger(Mailer.class);

	public record Mail(String to, String subject, String text, String html) {
	}

	/** 다시 해 볼 만한 실패인지는 모름 → 보내는 쪽이 횟수로 판단 */
	public static class MailFailed extends RuntimeException {

		public MailFailed(String message, Throwable cause) {
			super(message, cause);
		}

	}

	private final ObjectProvider<JavaMailSender> sender;
	private final boolean enabled;
	private final String from;
	private final Deque<Mail> sent = new ConcurrentLinkedDeque<>();

	public Mailer(ObjectProvider<JavaMailSender> sender, @Value("${lftall.mail.enabled:true}") boolean enabled,
			@Value("${lftall.mail.from:LFTALL <no-reply@lftall.com>}") String from) {
		this.sender = sender;
		this.enabled = enabled;
		this.from = from;
	}

	public void send(Mail mail) {
		JavaMailSender smtp = enabled ? sender.getIfAvailable() : null;
		if (smtp == null) {
			log.info("[가짜 메일 → {}] {}", mail.to(), mail.subject());
			sent.add(mail);
			return;
		}
		try {
			var message = smtp.createMimeMessage();
			var helper = new MimeMessageHelper(message, true, "UTF-8");
			helper.setFrom(from);
			helper.setTo(mail.to());
			helper.setSubject(mail.subject());
			helper.setText(mail.text(), mail.html()); // 글자 버전 + HTML
			smtp.send(message);
		}
		catch (MessagingException | MailException e) {
			throw new MailFailed("메일 발송 실패: " + e.getMessage(), e);
		}
	}

	// ─────────── 테스트용 ───────────

	/** 보낸 척한 메일 (lftall.mail.enabled=false 일 때) */
	public List<Mail> sent() {
		return new ArrayList<>(sent);
	}

	public List<Mail> sentTo(String to) {
		return sent.stream().filter(m -> m.to().equalsIgnoreCase(to)).toList();
	}

}
