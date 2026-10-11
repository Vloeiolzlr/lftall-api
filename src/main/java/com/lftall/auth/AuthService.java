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
import com.lftall.common.error.ApiException;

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
	/** 없는 이메일도 비밀번호 비교 시간을 똑같이 써서, 응답 시간으로 가입 여부를 못 알아내게 */
	private final String dummyHash;

	public AuthService(UserRepository users, SessionService sessions, PasswordEncoder encoder, JdbcTemplate jdbc) {
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.jdbc = jdbc;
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
		// mainGameTitle · gameTitles 는 선수 프로필 · 구단 단계(2-2 · 3)에서 저장
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	@Transactional
	public LoggedIn login(String email, String password, String userAgent, String ip) {
		User user = users.findByEmail(email.trim()).orElse(null);
		String hash = (user == null || user.getPasswordHash() == null) ? dummyHash : user.getPasswordHash();
		boolean ok = encoder.matches(password, hash) && user != null && user.getPasswordHash() != null;
		if (!ok) {
			// 이메일이 없는지 · 비밀번호가 틀렸는지 · 소셜 전용인지 구분하지 않음
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 맞지 않습니다");
		}
		checkCanLogin(user);
		return new LoggedIn(sessions.create(user.getId(), userAgent, ip), user);
	}

	/** 정지 · 탈퇴 대기 회원은 로그인 막음 */
	static void checkCanLogin(User user) {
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
		}
	}

	/** 헤더 표시 정보 (+ 가입 방식 · 디스코드 아이디) */
	@Transactional(readOnly = true)
	public AuthUser authUser(User user, String provider) {
		List<String> discord = jdbc.queryForList(
				"SELECT handle FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'", String.class,
				user.getId());
		return new AuthUser(user.getDisplayName(), user.getEmail(), provider,
				discord.isEmpty() ? null : discord.getFirst());
	}

	@Transactional(readOnly = true)
	public User get(UUID userId) {
		return users.findById(userId).orElseThrow(ApiException::unauthorized);
	}

	private static String displayName(SignupBody b, String email) {
		String name = b.role() == User.Role.ORG ? b.orgName() : b.nickname();
		if (name == null || name.isBlank()) {
			name = email.substring(0, email.indexOf('@')); // 이름을 안 주면 이메일 앞부분
		}
		return name.trim();
	}

}
