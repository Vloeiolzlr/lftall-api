package com.lftall.admin;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import com.lftall.admin.AdminAccountDtos.AdminAccount;
import com.lftall.admin.AdminAccountDtos.Disabled;
import com.lftall.admin.AdminAccountDtos.Invite;
import com.lftall.admin.AdminAccountDtos.InviteBody;
import com.lftall.admin.AdminAccountDtos.InviteInfo;
import com.lftall.admin.AdminAccountRepository.Row;
import com.lftall.admin.AdminAccountRepository.Target;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.auth.SessionService;
import com.lftall.common.error.ApiException;
import com.lftall.common.mail.Mailer;
import com.lftall.common.mail.Mailer.Mail;

/**
 * 관리자 계정 (SUPER 만, 2026-10-13 결정 #51).
 * - 초대: 72시간 링크 메일. 이미 관리자 이메일 409 ADMIN_EMAIL_TAKEN, 일반 회원 이메일 409 EMAIL_IN_USE
 * - 재발송: 새 링크 + 72시간 (이전 링크 무효, 기한 지난 초대도 가능) · 취소: 줄 삭제 → 같은 이메일 다시 초대 가능
 * - 본인 대상 409 SELF_CHANGE, 활성 SUPER 가 1명뿐이면 강등 · 비활성화 409 LAST_SUPER
 * - 비활성화: 세션 · 로그인 challenge 즉시 폐기 / 다시 켜기 · 2단계 초기화: 비밀 키 지움 → 다음 로그인 때 QR 등록
 * - 수락: 비밀번호만 받아 회원 줄(role ADMIN) 생성, 2단계 인증은 첫 관리자 로그인(setup=true)에서
 * - 모든 처리는 처리 기록 (category ADMIN, link admins). 대상에게 따로 알림은 안 보냄 (초대 메일만)
 */
@Service
public class AdminAccountService {

	static final Duration INVITE_TTL = Duration.ofHours(72);
	private static final SecureRandom RANDOM = new SecureRandom();

	private final AdminAccountRepository repo;
	private final AdminRepository admins;
	private final SessionService sessions;
	private final PasswordEncoder encoder;
	private final AuditLog audit;
	private final Mailer mailer;
	private final String webUrl;

	public AdminAccountService(AdminAccountRepository repo, AdminRepository admins, SessionService sessions,
			PasswordEncoder encoder, AuditLog audit, Mailer mailer,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.repo = repo;
		this.admins = admins;
		this.sessions = sessions;
		this.encoder = encoder;
		this.audit = audit;
		this.mailer = mailer;
		this.webUrl = webUrl;
	}

	// ─────────── 목록 ───────────

	@Transactional(readOnly = true)
	public List<AdminAccount> list() {
		return repo.list().stream().map(AdminAccountService::map).toList();
	}

	// ─────────── 초대 · 재발송 · 취소 ───────────

	@Transactional
	public UUID invite(Admin me, InviteBody body, String ip) {
		String name = body.name().strip();
		String email = body.email().strip().toLowerCase(Locale.ROOT);
		if (repo.adminEmailTaken(email)) {
			throw adminEmailTaken();
		}
		if (repo.userEmailTaken(email)) {
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_IN_USE", "회원이 쓰고 있는 이메일입니다. 관리자는 다른 이메일로 초대해 주세요");
		}
		String token = newToken();
		Instant expires = Instant.now().plus(INVITE_TTL);
		UUID id;
		try {
			id = repo.insertInvite(name, email, body.level(), me.id(), hash(token), expires);
		}
		catch (DuplicateKeyException e) { // 같은 이메일을 동시에 초대
			throw adminEmailTaken();
		}
		audit.write(me, new Entry("관리자 초대", Category.ADMIN, Tone.banner, "ADMIN", id.toString(), label(name), email,
				"admins"), ip);
		sendInvite(email, name, body.level(), me, token);
		return id;
	}

	@Transactional
	public void resend(Admin me, UUID id, String ip) {
		Target t = invited(id);
		String token = newToken();
		repo.renewInvite(t.id(), me.id(), hash(token), Instant.now().plus(INVITE_TTL));
		audit.write(me, new Entry("관리자 초대 재발송", Category.ADMIN, Tone.banner, "ADMIN", t.id().toString(),
				label(t.name()), t.email(), "admins"), ip);
		sendInvite(t.email(), t.name(), t.level(), me, token);
	}

	@Transactional
	public void cancel(Admin me, UUID id, String ip) {
		Target t = invited(id);
		repo.deleteInvite(t.id());
		audit.write(me, new Entry("관리자 초대 취소", Category.ADMIN, Tone.reject, "ADMIN", t.id().toString(),
				label(t.name()), t.email(), "admins"), ip);
	}

	// ─────────── 등급 · 활성/비활성 · 2단계 ───────────

	@Transactional
	public void changeLevel(Admin me, UUID id, String level, String ip) {
		Target t = other(me, id);
		if (t.level().equals(level)) {
			return; // 그대로면 기록도 안 남김
		}
		if ("SUPER".equals(t.level()) && t.status() == AdminStatus.ACTIVE) {
			keepOneSuper();
		}
		repo.setLevel(t.id(), level);
		audit.write(me, new Entry("관리자 등급 변경", Category.ADMIN, Tone.banner, "ADMIN", t.id().toString(),
				label(t.name()), levelLabel(t.level()) + " → " + levelLabel(level), "admins"), ip);
	}

	@Transactional
	public void disable(Admin me, UUID id, String ip) {
		Target t = other(me, id);
		if (t.status() != AdminStatus.ACTIVE) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_ACTIVE", "활성 상태인 관리자만 비활성화할 수 있습니다");
		}
		if ("SUPER".equals(t.level())) {
			keepOneSuper();
		}
		repo.disable(t.id(), me.id());
		sessions.revokeAll(t.userId()); // 지금 열린 화면도 다음 요청부터 막힘
		audit.write(me, new Entry("관리자 비활성화", Category.ADMIN, Tone.suspend, "ADMIN", t.id().toString(),
				label(t.name()), "", "admins"), ip);
	}

	@Transactional
	public void enable(Admin me, UUID id, String ip) {
		Target t = other(me, id);
		if (t.status() != AdminStatus.DISABLED) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_DISABLED", "비활성 상태인 관리자만 다시 켤 수 있습니다");
		}
		repo.enable(t.id());
		audit.write(me, new Entry("관리자 활성화", Category.ADMIN, Tone.approve, "ADMIN", t.id().toString(),
				label(t.name()), "2단계 인증 다시 등록", "admins"), ip);
	}

	@Transactional
	public void resetTwoFactor(Admin me, UUID id, String ip) {
		Target t = other(me, id);
		if (t.status() != AdminStatus.ACTIVE) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_ACTIVE", "활성 상태인 관리자만 2단계 인증을 초기화할 수 있습니다");
		}
		repo.resetTwoFactor(t.id());
		sessions.revokeAll(t.userId());
		audit.write(me, new Entry("관리자 2단계 인증 초기화", Category.ADMIN, Tone.hide, "ADMIN", t.id().toString(),
				label(t.name()), "다음 로그인 때 다시 등록", "admins"), ip);
	}

	// ─────────── 이름 (본인) ───────────

	@Transactional
	public void rename(Admin me, String name, String ip) {
		String n = name.strip();
		if (n.equals(me.name())) {
			return;
		}
		repo.rename(me.id(), me.userId(), n);
		audit.write(me, new Entry("관리자 이름 변경", Category.ADMIN, Tone.banner, "ADMIN", me.id().toString(), label(n),
				me.name() + " → " + n, "admins"), ip);
	}

	// ─────────── 초대 수락 (로그인 전) ───────────

	@Transactional(readOnly = true)
	public InviteInfo inviteInfo(String token) {
		Target t = byToken(token, false);
		return new InviteInfo(t.name(), t.email(), t.level(), t.inviteExpiresAt());
	}

	@Transactional
	public void accept(String token, String password, String ip) {
		Target t = byToken(token, true);
		try {
			repo.accept(t.id(), t.email(), encoder.encode(password), t.name());
		}
		catch (DuplicateKeyException e) { // 초대한 뒤 같은 이메일로 일반 가입함
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_IN_USE", "이미 회원이 쓰고 있는 이메일입니다. 최고관리자에게 문의해 주세요");
		}
		Admin joined = admins.byId(t.id()).orElseThrow();
		audit.write(joined, new Entry("관리자 초대 수락", Category.ADMIN, Tone.approve, "ADMIN", t.id().toString(),
				label(t.name()), t.email(), "admins"), ip);
	}

	// ─────────── 안쪽 ───────────

	private Target invited(UUID id) {
		Target t = repo.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() != AdminStatus.INVITED) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_INVITED", "초대 중인 관리자가 아닙니다");
		}
		return t;
	}

	/** 다른 관리자 (본인이면 409) */
	private Target other(Admin me, UUID id) {
		if (me.id().equals(id)) {
			throw new ApiException(HttpStatus.CONFLICT, "SELF_CHANGE", "본인 계정은 바꿀 수 없습니다");
		}
		return repo.lock(id).orElseThrow(ApiException::notFound);
	}

	/** 대상이 활성 SUPER 일 때 부름 — 대상을 빼면 0명이면 막음 */
	private void keepOneSuper() {
		if (repo.lockActiveSupers() <= 1) {
			throw new ApiException(HttpStatus.CONFLICT, "LAST_SUPER", "마지막 최고관리자는 강등하거나 비활성화할 수 없습니다");
		}
	}

	private Target byToken(String token, boolean lock) {
		Target t = token == null || token.isBlank() || token.length() > 100 ? null
				: repo.byInvite(hash(token.strip()), lock).orElse(null);
		if (t == null) {
			throw new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "초대 링크가 올바르지 않습니다. 최고관리자에게 다시 요청해 주세요");
		}
		if (!t.inviteExpiresAt().isAfter(Instant.now())) {
			throw new ApiException(HttpStatus.GONE, "INVITE_EXPIRED", "초대 링크가 만료되었습니다. 최고관리자에게 다시 보내 달라고 요청해 주세요");
		}
		return t;
	}

	private void sendInvite(String email, String name, String level, Admin by, String token) {
		String link = UriComponentsBuilder.fromUriString(webUrl).path("/admin/invite").queryParam("token", token)
				.encode().build().toUriString();
		String title = "LFTALL " + levelLabel(level) + "로 초대되었어요";
		String body = by.actorName() + " 님이 " + name + " 님을 LFTALL 관리자(" + levelLabel(level)
				+ ")로 초대했습니다. 72시간 안에 아래 링크에서 비밀번호를 정해 주세요. 첫 로그인 때 인증 앱(2단계 인증)을 등록합니다.";
		String text = title + "\n\n" + body + "\n\n초대 수락: " + link;
		String html = "<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">"
				+ "<p style=\"font-size:17px;font-weight:700\">" + HtmlUtils.htmlEscape(title) + "</p>"
				+ "<p>" + HtmlUtils.htmlEscape(body) + "</p>"
				+ "<p><a href=\"" + HtmlUtils.htmlEscape(link) + "\" style=\"display:inline-block;padding:10px 16px;"
				+ "background:#111;color:#fff;border-radius:8px;text-decoration:none\">초대 수락</a></p>"
				+ "<p style=\"color:#888;font-size:13px\">본인이 요청한 초대가 아니면 이 메일을 무시해 주세요.</p></div>";
		try {
			mailer.send(new Mail(email, "[LFTALL] " + title, text, html));
		}
		catch (Mailer.MailFailed e) { // 메일이 안 가면 초대도 취소 (트랜잭션 롤백)
			throw new ApiException(HttpStatus.BAD_GATEWAY, "MAIL_FAILED", "초대 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요");
		}
	}

	private static AdminAccount map(Row r) {
		Invite invite = r.status() == AdminStatus.INVITED
				? new Invite(r.invitedAt(), r.inviterName() == null ? "" : Admin.actorName(r.inviterLevel(), r.inviterName()),
						r.inviteExpiresAt())
				: null;
		Disabled disabled = r.status() == AdminStatus.DISABLED
				? new Disabled(r.disabledAt(), r.disablerName() == null ? "" : Admin.actorName(r.disablerLevel(), r.disablerName()),
						r.disabledReason() == null ? "" : r.disabledReason())
				: null;
		String location = r.lastLocation() == null ? null : AdminAccountDtos.maskIp(r.lastLocation());
		return new AdminAccount(r.id().toString(), r.name(), r.email(), r.level(), r.status().name(), r.joinedAt(),
				r.lastLoginAt(), location, r.twoFactor(), invite, disabled);
	}

	private static ApiException adminEmailTaken() {
		return new ApiException(HttpStatus.CONFLICT, "ADMIN_EMAIL_TAKEN", "이미 등록된 관리자 이메일입니다");
	}

	private static String label(String name) {
		return "관리자 · " + name;
	}

	private static String levelLabel(String level) {
		return "SUPER".equals(level) ? "최고관리자" : "운영자";
	}

	private static String newToken() {
		byte[] b = new byte[32];
		RANDOM.nextBytes(b);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	private static String hash(String token) {
		return HexFormat.of().formatHex(SessionService.hash(token));
	}

}
