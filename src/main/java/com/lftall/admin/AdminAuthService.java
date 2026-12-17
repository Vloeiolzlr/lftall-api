package com.lftall.admin;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.OptionalLong;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminDtos.AdminChallenge;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AdminRepository.Challenge;
import com.lftall.auth.AuthService;
import com.lftall.auth.AuthService.LoggedIn;
import com.lftall.auth.SessionService;
import com.lftall.auth.User;
import com.lftall.auth.UserRepository;
import com.lftall.common.error.ApiException;

/**
 * 관리자 로그인 (2026-10-12 결정, #37). 비밀번호 → challenge(5분 · 1회용) → 인증 앱 6자리 코드 → 12시간 세션.
 * - 일반 로그인은 관리자를 401 로 막음 (AuthService) → 2단계 인증을 건너뛸 수 없음
 * - 처음이면 새 비밀 키를 challenge 에 들고 있다가 코드가 맞을 때 등록 (QR 만 찍고 그만두면 등록 안 됨)
 * - 코드 5번 틀리면 challenge 폐기 → 비밀번호부터 다시
 */
@Service
public class AdminAuthService {

	static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
	static final int MAX_ATTEMPTS = 5;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final AdminRepository admins;
	private final UserRepository users;
	private final SessionService sessions;
	private final PasswordEncoder encoder;
	private final Totp totp;
	/** 없는 이메일도 비밀번호 비교 시간을 똑같이 */
	private final String dummyHash;

	public AdminAuthService(AdminRepository admins, UserRepository users, SessionService sessions,
			PasswordEncoder encoder, Totp totp) {
		this.admins = admins;
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.totp = totp;
		this.dummyHash = encoder.encode("dummy-password-for-timing");
	}

	@Transactional
	public AdminChallenge login(String email, String password) {
		User user = users.findByEmail(email.trim()).orElse(null);
		String hash = (user == null || user.getPasswordHash() == null) ? dummyHash : user.getPasswordHash();
		boolean pwOk = encoder.matches(password, hash) && user != null && user.getPasswordHash() != null;
		Admin admin = pwOk && user.getRole() == User.Role.ADMIN ? admins.byUser(user.getId()).orElse(null) : null;
		if (admin == null || admin.status() != AdminStatus.ACTIVE) {
			// 일반 로그인과 같은 문구 — 관리자 계정이 있는지 드러내지 않음
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 맞지 않습니다");
		}
		AuthService.checkCanLogin(user);

		String token = newToken();
		String secret = admin.totpSecret() == null ? Totp.newSecret() : null;
		admins.insertChallenge(admin.id(), SessionService.hash(token), secret == null ? null : totp.encrypt(secret),
				Instant.now().plus(CHALLENGE_TTL));
		return new AdminChallenge(token, secret != null, secret == null ? null : Totp.otpauthUrl(secret, admin.email()));
	}

	/** 코드가 맞으면 관리자 세션. 틀린 코드는 noRollbackFor 로 실패 횟수를 남김 */
	@Transactional(noRollbackFor = ApiException.class)
	public LoggedIn verify(String challengeToken, String code, String userAgent, String ip) {
		Challenge c = challengeToken.length() > 100 ? null
				: admins.challenge(SessionService.hash(challengeToken)).orElse(null);
		if (c == null) {
			throw expired();
		}
		Admin admin = admins.byId(c.adminId()).orElse(null);
		if (admin == null || admin.status() != AdminStatus.ACTIVE) {
			admins.deleteChallenge(c.id());
			throw expired();
		}
		String secret = totp.decrypt(c.setupSecret() != null ? c.setupSecret() : admin.totpSecret());
		OptionalLong step = Totp.verify(secret, code.trim(), Instant.now(), admin.totpLastStep());
		if (step.isEmpty() || !admins.markLogin(admin.id(), step.getAsLong(), c.setupSecret(), ip)) {
			if (c.attempts() + 1 >= MAX_ATTEMPTS) {
				admins.deleteChallenge(c.id());
				throw new ApiException(HttpStatus.UNAUTHORIZED, "TOO_MANY_ATTEMPTS", "코드를 여러 번 틀렸습니다. 다시 로그인해 주세요");
			}
			admins.countFail(c.id());
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CODE", "인증 코드가 맞지 않습니다");
		}
		admins.deleteChallenge(c.id());
		User user = users.findById(admin.userId()).orElseThrow(AdminAuthService::expired);
		return new LoggedIn(sessions.createAdmin(user.getId(), userAgent, ip), user);
	}

	private static ApiException expired() {
		return new ApiException(HttpStatus.UNAUTHORIZED, "CHALLENGE_EXPIRED", "로그인 시간이 지났습니다. 다시 로그인해 주세요");
	}

	private static String newToken() {
		byte[] b = new byte[32];
		RANDOM.nextBytes(b);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

}
