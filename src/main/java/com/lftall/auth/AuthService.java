package com.lftall.auth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.AuthDtos.AuthUser;
import com.lftall.auth.AuthDtos.OAuthSignupBody;
import com.lftall.auth.AuthDtos.SignupBody;
import com.lftall.common.Codes.Game;
import com.lftall.common.Lang;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerService;

/** 이메일 가입 · 로그인. 세션 발급은 SessionService, 쿠키는 컨트롤러가 씀 */
@Service
public class AuthService {

	/** 로그인 성공 결과 — 쿠키 · 응답 바디를 만들 재료 */
	public record LoggedIn(String token, User user) {
	}

	private final UserRepository users;
	private final SessionService sessions;
	private final PasswordEncoder encoder;
	private final JdbcTemplate jdbc;
	private final PlayerService players;
	private final EmailCodeService codes;
	private final OAuthSignupService signups;
	/** 없는 이메일도 비밀번호 비교 시간을 똑같이 써서, 응답 시간으로 가입 여부를 못 알아내게 */
	private final String dummyHash;

	public AuthService(UserRepository users, SessionService sessions, PasswordEncoder encoder, JdbcTemplate jdbc,
			PlayerService players, EmailCodeService codes, OAuthSignupService signups) {
		this.signups = signups;
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.jdbc = jdbc;
		this.players = players;
		this.codes = codes;
		this.dummyHash = encoder.encode("dummy-password-for-timing");
	}

	@Transactional
	public LoggedIn signup(SignupBody body, String userAgent, String ip) {
		if (body.role() == User.Role.ADMIN) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ROLE", "가입할 수 없는 회원 종류입니다");
		}
		if (body.role() == User.Role.HOST && (body.hostName() == null || body.hostName().isBlank())) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "주최자 이름을 입력해 주세요");
		}
		if (!body.agreedToTerms()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "TERMS_REQUIRED", "약관에 동의해 주세요");
		}
		String email = body.email().trim();
		requireOrgName(body.role(), body.orgName());
		if (users.existsByEmail(email)) {
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
		}
		// 메일로 받은 6자리 코드 (#104). 가입이 다른 이유(닉네임 겹침 등)로 실패하면 코드는 그대로 남음
		UUID codeId = null;
		if (codes.required()) {
			if (body.emailCode() == null || body.emailCode().isBlank()) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_CODE_REQUIRED", "이메일로 받은 인증 코드를 넣어 주세요");
			}
			codeId = codes.check(email, EmailCodeService.Purpose.SIGNUP, body.emailCode());
		}
		User user = new User(email, encoder.encode(body.password()), body.role(), displayName(body, email));
		user.useLocale(body.locale());
		user.agreeToTerms(Instant.now());
		try {
			users.saveAndFlush(user);
		}
		catch (DataIntegrityViolationException e) { // 동시에 같은 이메일로 가입한 경우
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
		}
		if (codeId != null) {
			codes.consume(codeId);
		}
		markVerified(user.getId());
		if (user.getRole() == User.Role.PLAYER) {
			// 선수 프로필 줄 (닉네임 · 대표 게임). 닉네임을 직접 적었으면 겹칠 때 409, 이메일 앞부분이면 숫자를 붙임
			boolean typed = body.nickname() != null && !body.nickname().isBlank();
			players.createForSignup(user.getId(), user.getDisplayName(), body.mainGameTitle(), !typed);
		}
		else if (user.getRole() == User.Role.ORG) {
			createOrg(user, body.gameTitles());
		}
		// HOST(주최자, #142) — 선수 프로필 · 구단 줄 없음. 이름은 users.display_name
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	/**
	 * 소셜 첫 가입 마치기 (#154) — 고르는 화면에서 회원 종류 · 이름 · 약관.
	 * 비밀번호 없음, 약관 동의 시각 = 지금, 제공자가 확인한 이메일이면 인증됨. 끝나면 대기 줄을 지움
	 */
	@Transactional
	public LoggedIn oauthSignup(OAuthSignupService.Pending p, OAuthSignupBody body, String userAgent, String ip) {
		if (body.role() == User.Role.ADMIN) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ROLE", "가입할 수 없는 회원 종류입니다");
		}
		if (!body.agreedToTerms()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "TERMS_REQUIRED", "약관에 동의해 주세요");
		}
		requireOrgName(body.role(), body.orgName());
		if (users.existsByEmail(p.email())) { // 30분 사이에 같은 이메일로 따로 가입함
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다. 다시 로그인해 주세요");
		}
		String typed = switch (body.role()) {
			case ORG -> body.orgName();
			case HOST -> body.hostName();
			default -> body.nickname();
		};
		boolean isTyped = typed != null && !typed.isBlank();
		String name = isTyped ? typed.trim()
				: (p.name() != null && !p.name().isBlank()) ? p.name().trim()
				: p.email().substring(0, p.email().indexOf('@'));
		int max = body.role() == User.Role.PLAYER ? 30 : 50; // 선수 닉네임 30자 · 구단 · 주최자 이름 50자
		User user = new User(p.email(), null, body.role(), name.length() > max ? name.substring(0, max) : name);
		user.useLocale(body.locale());
		user.agreeToTerms(Instant.now());
		try {
			users.saveAndFlush(user);
			jdbc.update("""
					INSERT INTO user_identities (user_id, provider, provider_user_id, handle, display_name)
					VALUES (?, ?, ?, ?, ?)
					""", user.getId(), p.provider(), p.providerUserId(), p.handle(), p.name());
		}
		catch (DataIntegrityViolationException e) { // 같은 대기로 두 번 누름 · 동시에 같은 이메일
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다. 다시 로그인해 주세요");
		}
		if (p.emailVerified()) { // 구글 · 디스코드가 확인한 이메일 = 인증됨 (#104)
			markVerified(user.getId());
		}
		if (user.getRole() == User.Role.PLAYER) { // 직접 적은 닉네임이 겹치면 409, 소셜 이름이면 숫자 4자리를 붙임
			players.createForSignup(user.getId(), user.getDisplayName(), body.mainGameTitle(), !isTyped);
		}
		else if (user.getRole() == User.Role.ORG) { // 구단 줄 — 나머지는 프론트 /me/org/new 에서
			createOrg(user, body.gameTitles());
		}
		signups.delete(p.id());
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	/** 가입 인증 코드 메일 (#104). 이미 가입된 이메일이면 409 (가입 화면도 같은 걸 알려 줌). locale = 가입 화면 언어 (#161) */
	public void sendSignupCode(String email, String locale) {
		if (users.existsByEmail(email.trim())) {
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
		}
		codes.send(email, EmailCodeService.Purpose.SIGNUP, null, Lang.of(locale));
	}

	@Transactional
	public LoggedIn login(String email, String password, String emailCode, String userAgent, String ip) {
		User user = users.findByEmail(email.trim()).orElse(null);
		String hash = (user == null || user.getPasswordHash() == null) ? dummyHash : user.getPasswordHash();
		boolean ok = encoder.matches(password, hash) && user != null && user.getPasswordHash() != null
				&& user.getRole() != User.Role.ADMIN; // 관리자는 2단계 인증이 있는 /api/auth/admin/login 으로만 (#37)
		if (!ok) {
			// 이메일이 없는지 · 비밀번호가 틀렸는지 · 소셜 전용인지 · 관리자인지 구분하지 않음
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 맞지 않습니다");
		}
		checkCanLogin(user);
		if (codes.required() && !verified(user.getId())) {
			// 인증 전에 가입한 이메일 회원 (#104) — 코드 메일을 보내고 403, 코드와 같이 다시 로그인하면 인증 · 로그인
			if (emailCode == null || emailCode.isBlank()) {
				try {
					codes.send(user.getEmail(), EmailCodeService.Purpose.LOGIN, user.getDisplayName(),
							Lang.of(user.getLocale()));
				}
				catch (ApiException e) { // 1분 안에 다시 누름 · 하루 횟수 · 메일 실패 — 이미 보낸 코드를 쓰면 됨
				}
				throw new ApiException(HttpStatus.FORBIDDEN, "EMAIL_VERIFY_REQUIRED",
						"이메일 인증이 필요해요. " + user.getEmail() + " 로 보낸 6자리 코드를 넣어 주세요");
			}
			codes.consume(codes.check(user.getEmail(), EmailCodeService.Purpose.LOGIN, emailCode));
			markVerified(user.getId());
		}
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	private boolean verified(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?", Boolean.class, userId));
	}

	private void markVerified(UUID userId) {
		jdbc.update("UPDATE users SET email_verified_at = now() WHERE id = ? AND email_verified_at IS NULL", userId);
	}

	/** 정지 · 탈퇴 대기 회원은 로그인 막음 */
	public static void checkCanLogin(User user) {
		switch (user.getStatus()) {
			case ACTIVE -> {
			}
			case SUSPENDED -> {
				boolean over = !user.isSuspendPerm() && user.getSuspendedUntil() != null
						&& user.getSuspendedUntil().isBefore(Instant.now());
				if (!over) {
					throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "이용이 정지된 계정입니다");
				}
			}
			case WITHDRAWING ->
				throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_WITHDRAWING", "탈퇴 처리 중인 계정입니다");
			case DELETED -> // 이메일 · 로그인 연결을 지워서 실제로는 못 찾음 (6-9)
				throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 맞지 않습니다");
		}
	}

	/** 헤더 표시 정보 (+ 가입 방식 · 디스코드 아이디 · 사진: 선수 프로필 사진 · 구단 로고) */
	@Transactional(readOnly = true)
	public AuthUser authUser(User user, String provider) {
		List<String> discord = jdbc.queryForList(
				"SELECT handle FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'", String.class,
				user.getId());
		List<String> avatar = jdbc.queryForList("""
				SELECT avatar_url FROM player_profiles WHERE user_id = ? AND avatar_url <> ''
				UNION ALL
				SELECT logo_url FROM orgs WHERE owner_user_id = ? AND logo_url <> ''""", String.class,
				user.getId(), user.getId());
		return new AuthUser(user.getDisplayName(), user.getEmail(), provider,
				discord.isEmpty() ? null : discord.getFirst(), avatar.isEmpty() ? null : avatar.getFirst());
	}

	@Transactional(readOnly = true)
	public User get(UUID userId) {
		return users.findById(userId).orElseThrow(ApiException::unauthorized);
	}

	/** 구단 계정 = 구단 하나. 가입 때 이름 · 게임만, 나머지는 구단 단계(3)에서 */
	private void createOrg(User user, List<String> gameTitles) {
		var games = new java.util.LinkedHashSet<String>();
		for (String g : gameTitles == null ? List.<String>of() : gameTitles) {
			games.add(Game.parse(g).orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
					"게임(gameTitles)을 확인해 주세요")).name());
		}
		jdbc.update("INSERT INTO orgs (owner_user_id, name, games) VALUES (?, ?, string_to_array(?, ','))",
				user.getId(), user.getDisplayName(), String.join(",", games));
	}

	/** 구단 이름은 꼭 직접 적기 — 이메일 앞부분 · 소셜 이름이 구단명으로 공개되지 않게 (#191) */
	private static void requireOrgName(User.Role role, String orgName) {
		if (role == User.Role.ORG && (orgName == null || orgName.isBlank())) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "ORG_NAME_REQUIRED", "구단 이름을 입력해 주세요");
		}
	}

	private static String displayName(SignupBody b, String email) {
		String name = switch (b.role()) {
			case ORG -> b.orgName();
			case HOST -> b.hostName();
			default -> b.nickname();
		};
		if (name == null || name.isBlank()) {
			name = email.substring(0, email.indexOf('@')); // 이름을 안 주면 이메일 앞부분
		}
		return name.trim();
	}

}
