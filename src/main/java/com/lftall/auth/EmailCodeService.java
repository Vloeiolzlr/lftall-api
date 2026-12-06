package com.lftall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.lftall.common.Lang;
import com.lftall.common.error.ApiException;
import com.lftall.common.mail.Mailer;
import com.lftall.common.mail.Mailer.Mail;

/**
 * 이메일 인증 코드 (#104, V24 email_codes)
 * - SIGNUP: 가입 화면에서 "코드 받기" → 가입할 때 같이 보냄
 * - LOGIN: 인증 안 된 예전 이메일 회원이 비밀번호를 맞게 넣으면 자동으로 보냄 → 로그인할 때 같이 보냄
 * 6자리 · 10분 · 1회용, 다시 받기는 1분에 한 번 · 이메일당 하루 10번, 5번 틀리면 그 코드는 끝.
 * lftall.auth.email-code=false 면 코드 없이 가입 · 로그인 (테스트용, 운영은 켜져 있어야 시작됨)
 */
@Service
public class EmailCodeService {

	public enum Purpose {
		SIGNUP, LOGIN
	}

	public static final Duration TTL = Duration.ofMinutes(10);
	static final Duration RESEND_AFTER = Duration.ofMinutes(1);
	static final int DAILY_MAX = 10;
	static final int MAX_ATTEMPTS = 5;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final JdbcTemplate jdbc;
	private final Mailer mailer;
	private boolean required; // 테스트가 켜고 끔 (EmailVerifyFlowTest)

	public EmailCodeService(JdbcTemplate jdbc, Mailer mailer,
			@Value("${lftall.auth.email-code:true}") boolean required) {
		this.jdbc = jdbc;
		this.mailer = mailer;
		this.required = required;
	}

	/** 코드가 있어야 가입 · 로그인되는지 */
	public boolean required() {
		return required;
	}

	/**
	 * 새 코드를 메일로. 안 쓴 예전 코드는 지움.
	 * 1분 안에 또 부르면 429 EMAIL_CODE_TOO_SOON, 하루 10번 넘으면 429 EMAIL_CODE_LIMIT.
	 * 로그인은 코드를 보낸 뒤 403 으로 끝나서, 보낸 코드가 같이 지워지지 않게 따로 커밋. lang = 메일 언어 (#161)
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void send(String email, Purpose purpose, String name, Lang lang) {
		String to = email.trim();
		Instant now = Instant.now();
		List<Timestamp> recent = jdbc.queryForList(
				"SELECT created_at FROM email_codes WHERE email = ? AND created_at > ? ORDER BY created_at DESC",
				Timestamp.class, to, Timestamp.from(now.minus(Duration.ofDays(1))));
		if (!recent.isEmpty() && recent.getFirst().toInstant().isAfter(now.minus(RESEND_AFTER))) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "EMAIL_CODE_TOO_SOON", "코드는 1분에 한 번 받을 수 있어요");
		}
		if (recent.size() >= DAILY_MAX) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "EMAIL_CODE_LIMIT",
					"오늘은 코드를 더 받을 수 없어요. 내일 다시 해 주세요");
		}
		jdbc.update("DELETE FROM email_codes WHERE email = ? AND purpose = ? AND used_at IS NULL", to, purpose.name());
		String code = String.format("%06d", RANDOM.nextInt(1_000_000));
		jdbc.update("""
				INSERT INTO email_codes (email, purpose, code_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?)
				""", to, purpose.name(), hash(to, code), Timestamp.from(now), Timestamp.from(now.plus(TTL)));
		try {
			mailer.send(lang == Lang.EN ? mailEn(to, code, name, purpose) : mail(to, code, name, purpose));
		}
		catch (Mailer.MailFailed e) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_FAILED",
					"메일을 보내지 못했어요. 잠시 뒤 다시 해 주세요");
		}
	}

	/**
	 * 코드 확인 — 맞으면 그 코드 id (쓴 표시는 consume 이 부른 쪽 트랜잭션에서).
	 * 틀린 횟수는 가입 · 로그인이 실패해도 남아야 해서 따로 커밋.
	 * 없거나 · 만료 · 5번 틀림 → 400 EMAIL_CODE_EXPIRED, 틀림 → 400 EMAIL_CODE_INVALID
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = ApiException.class)
	public UUID check(String email, Purpose purpose, String code) {
		String to = email.trim();
		List<Row> rows = jdbc.query("""
				SELECT id, code_hash, attempts FROM email_codes
				 WHERE email = ? AND purpose = ? AND used_at IS NULL AND expires_at > now()
				 ORDER BY created_at DESC LIMIT 1
				   FOR UPDATE
				""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getInt(3)), to, purpose.name());
		if (rows.isEmpty() || rows.getFirst().attempts() >= MAX_ATTEMPTS) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_CODE_EXPIRED", "코드가 만료됐어요. 코드를 다시 받아 주세요");
		}
		Row r = rows.getFirst();
		String typed = code == null ? "" : code.strip();
		if (!typed.matches("\\d{6}") || !MessageDigest.isEqual(r.codeHash(), hash(to, typed))) {
			jdbc.update("UPDATE email_codes SET attempts = attempts + 1 WHERE id = ?", r.id());
			int left = MAX_ATTEMPTS - r.attempts() - 1;
			throw left > 0
					? new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_CODE_INVALID", "코드가 맞지 않아요 (" + left + "번 남음)")
					: new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_CODE_EXPIRED", "코드를 5번 틀렸어요. 코드를 다시 받아 주세요");
		}
		return r.id();
	}

	/** check 로 받은 코드를 씀 표시 — 동시에 두 번 쓰면 뒤엣것은 400 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void consume(UUID codeId) {
		int n = jdbc.update("UPDATE email_codes SET used_at = now() WHERE id = ? AND used_at IS NULL", codeId);
		if (n == 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_CODE_EXPIRED", "코드가 만료됐어요. 코드를 다시 받아 주세요");
		}
	}

	/** 하루 지난 코드 줄 삭제 (SessionPurgeJob 이 매일) */
	@Transactional
	public int purgeOld() {
		return jdbc.update("DELETE FROM email_codes WHERE created_at < now() - interval '1 day'");
	}

	private record Row(UUID id, byte[] codeHash, int attempts) {
	}

	/** 이메일까지 섞어서 해시 — 같은 코드라도 이메일마다 값이 다름 */
	static byte[] hash(String email, String code) {
		try {
			return MessageDigest.getInstance("SHA-256")
					.digest((email.toLowerCase(Locale.ROOT) + ":" + code).getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Mail mail(String to, String code, String name, Purpose purpose) {
		String title = "LFTALL 이메일 인증 코드";
		String body = (name == null || name.isBlank() ? "" : name + " 님, ")
				+ (purpose == Purpose.SIGNUP ? "가입 화면에" : "로그인 화면에")
				+ " 아래 6자리 코드를 넣어 주세요. 코드는 10분 동안 쓸 수 있습니다.";
		String text = title + "\n\n" + body + "\n\n" + code
				+ "\n\n본인이 요청하지 않았다면 이 메일을 무시해 주세요.";
		String html = "<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">"
				+ "<p style=\"font-size:17px;font-weight:700\">" + HtmlUtils.htmlEscape(title) + "</p>"
				+ "<p>" + HtmlUtils.htmlEscape(body) + "</p>"
				+ "<p style=\"font-size:28px;font-weight:800;letter-spacing:6px\">" + code + "</p>"
				+ "<p style=\"color:#888;font-size:13px\">본인이 요청하지 않았다면 이 메일을 무시해 주세요.</p></div>";
		return new Mail(to, "[LFTALL] 인증 코드 " + code, text, html);
	}

	/** 영어 메일 (#161) — 모양은 한국어와 같음 */
	private static Mail mailEn(String to, String code, String name, Purpose purpose) {
		String title = "Your LFTALL verification code";
		String screen = purpose == Purpose.SIGNUP ? "sign-up" : "log-in";
		String body = (name == null || name.isBlank() ? "Enter" : "Hi " + name + ", enter") + " the 6-digit code below on the "
				+ screen + " screen. The code works for 10 minutes.";
		String ignore = "If you didn't request this, you can ignore this email.";
		String text = title + "\n\n" + body + "\n\n" + code + "\n\n" + ignore;
		String html = "<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">"
				+ "<p style=\"font-size:17px;font-weight:700\">" + HtmlUtils.htmlEscape(title) + "</p>"
				+ "<p>" + HtmlUtils.htmlEscape(body) + "</p>"
				+ "<p style=\"font-size:28px;font-weight:800;letter-spacing:6px\">" + code + "</p>"
				+ "<p style=\"color:#888;font-size:13px\">" + ignore + "</p></div>";
		return new Mail(to, "[LFTALL] Verification code " + code, text, html);
	}

}
