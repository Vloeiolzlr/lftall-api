package com.lftall.auth;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import com.lftall.common.Lang;
import com.lftall.common.error.ApiException;
import com.lftall.common.mail.Mailer;
import com.lftall.common.mail.Mailer.Mail;

/**
 * 비밀번호 찾기 (7-11, #69, V19 password_resets)
 * - forgot: 가입된 이메일이면 재설정 링크 메일. 없어도 똑같이 끝남 (가입 여부 숨김), 같은 회원은 1분에 한 번만
 * - reset: 링크 30분 · 1회용. 바꾸면 그 회원 세션 모두 끊음 (다른 기기도 로그아웃)
 * 비밀번호 없는 구글 · 디스코드 계정도 이걸로 비밀번호를 만들 수 있음.
 * 관리자 · 탈퇴 대기 · 삭제된 회원은 메일을 안 보냄 (관리자는 최고관리자가 다시 초대)
 */
@Service
public class PasswordResetService {

	private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

	public static final Duration TTL = Duration.ofMinutes(30);
	private static final Duration RESEND_AFTER = Duration.ofMinutes(1);
	private static final SecureRandom RANDOM = new SecureRandom();

	private final UserRepository users;
	private final SessionService sessions;
	private final PasswordEncoder encoder;
	private final JdbcTemplate jdbc;
	private final Mailer mailer;
	private final String webUrl;

	public PasswordResetService(UserRepository users, SessionService sessions, PasswordEncoder encoder,
			JdbcTemplate jdbc, Mailer mailer, @Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.jdbc = jdbc;
		this.mailer = mailer;
		this.webUrl = webUrl;
	}

	@Transactional
	public void forgot(String email) {
		User user = users.findByEmail(email.trim()).orElse(null);
		if (user == null || user.getRole() == User.Role.ADMIN || user.getStatus() == User.Status.WITHDRAWING
				|| user.getStatus() == User.Status.DELETED) {
			return;
		}
		Instant now = Instant.now();
		Integer recent = jdbc.queryForObject(
				"SELECT count(*) FROM password_resets WHERE user_id = ? AND created_at > ?", Integer.class,
				user.getId(), Timestamp.from(now.minus(RESEND_AFTER)));
		if (recent != null && recent > 0) {
			return; // 버튼 연타 · 남의 메일함 폭탄 막기
		}
		jdbc.update("DELETE FROM password_resets WHERE user_id = ? AND used_at IS NULL", user.getId()); // 예전 링크는 무효
		String token = newToken();
		jdbc.update("INSERT INTO password_resets (user_id, token_hash, created_at, expires_at) VALUES (?, ?, ?, ?)",
				user.getId(), SessionService.hash(token), Timestamp.from(now), Timestamp.from(now.plus(TTL)));
		try {
			mailer.send(mail(user, token));
		}
		catch (Mailer.MailFailed e) { // 실패해도 응답은 같게 (가입 여부 숨김). 1분 뒤 다시 요청하면 됨
			log.warn("비밀번호 재설정 메일 실패: {}", e.getMessage());
		}
	}

	@Transactional
	public void reset(String token, String password) {
		List<Row> rows = token.length() > 100 ? List.of() : jdbc.query("""
				SELECT r.id, r.user_id
				  FROM password_resets r
				  JOIN users u ON u.id = r.user_id
				 WHERE r.token_hash = ?
				   AND r.used_at IS NULL
				   AND r.expires_at > now()
				   AND u.role <> 'ADMIN'
				   AND u.status IN ('ACTIVE', 'SUSPENDED')
				   FOR UPDATE OF r
				""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
				SessionService.hash(token.strip()));
		if (rows.isEmpty()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "RESET_LINK_INVALID",
					"링크가 만료되었거나 이미 사용되었습니다. 비밀번호 찾기를 다시 해 주세요");
		}
		Row r = rows.getFirst();
		// 메일 링크를 연 것 = 이메일 주인 확인 (#104)
		jdbc.update("UPDATE users SET password_hash = ?, email_verified_at = coalesce(email_verified_at, now()) WHERE id = ?",
				encoder.encode(password), r.userId());
		jdbc.update("UPDATE password_resets SET used_at = now() WHERE id = ?", r.id());
		jdbc.update("DELETE FROM password_resets WHERE user_id = ? AND used_at IS NULL", r.userId());
		sessions.revokeAll(r.userId());
	}

	private record Row(UUID id, UUID userId) {
	}

	private Mail mail(User user, String token) {
		Lang lang = Lang.of(user.getLocale());
		String link = UriComponentsBuilder.fromUriString(webUrl).path(lang.path("/reset")).queryParam("token", token)
				.encode().build().toUriString();
		if (lang == Lang.EN) {
			return mailEn(user, link);
		}
		String title = "LFTALL 비밀번호 재설정";
		String body = user.getDisplayName() + " 님, 아래 링크에서 새 비밀번호를 정해 주세요. 링크는 30분 동안 한 번만 쓸 수 있습니다."
				+ " 비밀번호를 바꾸면 로그인된 모든 기기에서 로그아웃됩니다.";
		String text = title + "\n\n" + body + "\n\n비밀번호 재설정: " + link;
		String html = "<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">"
				+ "<p style=\"font-size:17px;font-weight:700\">" + HtmlUtils.htmlEscape(title) + "</p>"
				+ "<p>" + HtmlUtils.htmlEscape(body) + "</p>"
				+ "<p><a href=\"" + HtmlUtils.htmlEscape(link) + "\" style=\"display:inline-block;padding:10px 16px;"
				+ "background:#111;color:#fff;border-radius:8px;text-decoration:none\">비밀번호 재설정</a></p>"
				+ "<p style=\"color:#888;font-size:13px\">본인이 요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 그대로입니다.</p></div>";
		return new Mail(user.getEmail(), "[LFTALL] " + title, text, html);
	}

	/** 영어 메일 (#161) — 회원 언어가 en 이면 링크도 /en/reset */
	private static Mail mailEn(User user, String link) {
		String title = "Reset your LFTALL password";
		String body = "Hi " + user.getDisplayName() + ", set a new password using the link below. The link works once, for 30 minutes."
				+ " Changing your password logs you out on every device.";
		String text = title + "\n\n" + body + "\n\nReset password: " + link;
		String html = "<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">"
				+ "<p style=\"font-size:17px;font-weight:700\">" + HtmlUtils.htmlEscape(title) + "</p>"
				+ "<p>" + HtmlUtils.htmlEscape(body) + "</p>"
				+ "<p><a href=\"" + HtmlUtils.htmlEscape(link) + "\" style=\"display:inline-block;padding:10px 16px;"
				+ "background:#111;color:#fff;border-radius:8px;text-decoration:none\">Reset password</a></p>"
				+ "<p style=\"color:#888;font-size:13px\">If you didn't request this, you can ignore this email. Your password stays the same.</p></div>";
		return new Mail(user.getEmail(), "[LFTALL] " + title, text, html);
	}

	private static String newToken() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

}
