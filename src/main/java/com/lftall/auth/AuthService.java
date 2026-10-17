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
import com.lftall.auth.AuthDtos.SignupBody;
import com.lftall.common.Codes.Game;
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
	/** 없는 이메일도 비밀번호 비교 시간을 똑같이 써서, 응답 시간으로 가입 여부를 못 알아내게 */
	private final String dummyHash;

	public AuthService(UserRepository users, SessionService sessions, PasswordEncoder encoder, JdbcTemplate jdbc,
			PlayerService players) {
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.jdbc = jdbc;
		this.players = players;
		this.dummyHash = encoder.encode("dummy-password-for-timing");
	}

	@Transactional
	public LoggedIn signup(SignupBody body, String userAgent, String ip) {
		if (body.role() == User.Role.ADMIN) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ROLE", "가입할 수 없는 회원 종류입니다");
		}
		if (!body.agreedToTerms()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "TERMS_REQUIRED", "약관에 동의해 주세요");
		}
		String email = body.email().trim();
		if (users.existsByEmail(email)) {
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
		}
		User user = new User(email, encoder.encode(body.password()), body.role(), displayName(body, email));
		user.agreeToTerms(Instant.now());
		try {
			users.saveAndFlush(user);
		}
		catch (DataIntegrityViolationException e) { // 동시에 같은 이메일로 가입한 경우
			throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
		}
		if (user.getRole() == User.Role.PLAYER) {
			// 선수 프로필 줄 (닉네임 · 대표 게임). 닉네임을 직접 적었으면 겹칠 때 409, 이메일 앞부분이면 숫자를 붙임
			boolean typed = body.nickname() != null && !body.nickname().isBlank();
			players.createForSignup(user.getId(), user.getDisplayName(), body.mainGameTitle(), !typed);
		}
		else {
			createOrg(user, body.gameTitles());
		}
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	@Transactional
	public LoggedIn login(String email, String password, String userAgent, String ip) {
		User user = users.findByEmail(email.trim()).orElse(null);
		String hash = (user == null || user.getPasswordHash() == null) ? dummyHash : user.getPasswordHash();
		boolean ok = encoder.matches(password, hash) && user != null && user.getPasswordHash() != null
				&& user.getRole() != User.Role.ADMIN; // 관리자는 2단계 인증이 있는 /api/auth/admin/login 으로만 (#37)
		if (!ok) {
			// 이메일이 없는지 · 비밀번호가 틀렸는지 · 소셜 전용인지 · 관리자인지 구분하지 않음
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 맞지 않습니다");
		}
		checkCanLogin(user);
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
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

	private static String displayName(SignupBody b, String email) {
		String name = b.role() == User.Role.ORG ? b.orgName() : b.nickname();
		if (name == null || name.isBlank()) {
			name = email.substring(0, email.indexOf('@')); // 이름을 안 주면 이메일 앞부분
		}
		return name.trim();
	}

}
