package com.lftall.auth;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.common.Lang;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 인증 요청 · 응답 모양 — 프론트 src/lib/api.ts 의 AuthTokens · SignupBody 와 필드 이름 · 선택 여부를 같게 */
public final class AuthDtos {

	private AuthDtos() {
	}

	/** emailCode: 인증 안 된 이메일 회원이 403 EMAIL_VERIFY_REQUIRED 를 받은 뒤 메일 코드와 함께 다시 보냄 (#104) */
	public record LoginBody(
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다") String email,
			@NotBlank(message = "비밀번호를 입력해 주세요") String password,
			@Size(max = 10) String emailCode) {
	}

	/** SignupBody — role 은 PLAYER | ORG | HOST (ADMIN 은 초대로만). emailCode: 메일로 받은 6자리 (#104). hostName: HOST 일 때 주최자 이름 (#142) */
	public record SignupBody(
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다") @Size(max = 254) String email,
			@NotBlank(message = "비밀번호를 입력해 주세요") @Password String password,
			@NotNull(message = "회원 종류를 골라 주세요") User.Role role,
			@Size(max = 30) String nickname,
			String mainGameTitle,
			@Size(max = 50) String orgName,
			List<String> gameTitles,
			@Size(max = 50, message = "주최자 이름은 50자까지입니다") String hostName,
			boolean agreedToTerms,
			@Size(max = 10) String emailCode,
			@Pattern(regexp = Lang.PATTERN, message = "locale 은 ko · en 중 하나입니다") String locale) {
	}

	/** GET /api/auth/oauth/signup — 소셜 첫 가입 고르는 화면 미리 채우기 (#154). provider: GOOGLE · DISCORD, role: 가입 화면에서 미리 고른 값 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OAuthSignupInfo(String provider, String email, String name, User.Role role) {
	}

	/** POST /api/auth/oauth/signup — SignupBody 에서 이메일 · 비밀번호 · 코드를 뺀 칸 (#154). 이름이 비면 소셜 이름 */
	public record OAuthSignupBody(
			@NotNull(message = "회원 종류를 골라 주세요") User.Role role,
			@Size(max = 30) String nickname,
			String mainGameTitle,
			@Size(max = 50) String orgName,
			List<String> gameTitles,
			@Size(max = 50, message = "주최자 이름은 50자까지입니다") String hostName,
			boolean agreedToTerms,
			@Pattern(regexp = Lang.PATTERN, message = "locale 은 ko · en 중 하나입니다") String locale) {
	}

	/** POST /api/auth/signup/code — 가입 인증 코드 메일 (#104) */
	public record SignupCodeBody(
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다") @Size(max = 254) String email,
			@Pattern(regexp = Lang.PATTERN, message = "locale 은 ko · en 중 하나입니다") String locale) {
	}

	/** POST /api/auth/password/forgot — 가입 여부와 상관없이 204 (7-11) */
	public record ForgotBody(
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다") @Size(max = 254) String email) {
	}

	/** POST /api/auth/password/reset — 메일 링크의 token + 새 비밀번호 (7-11) */
	public record ResetBody(
			@NotBlank(message = "링크가 올바르지 않습니다") @Size(max = 100) String token,
			@NotBlank(message = "비밀번호를 입력해 주세요") @Password String password) {
	}

	/** refresh — 바디에 없으면 쿠키 · Bearer 의 토큰을 씀 */
	public record RefreshBody(String refreshToken) {
	}

	/**
	 * AuthTokens. accessToken · refreshToken 은 프론트가 쿠키로 옮기기 전까지 쓰는 값 (= 세션 토큰).
	 * refresh 하면 새 토큰으로 바뀜.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AuthTokens(String accessToken, String refreshToken, User.Role role, AuthUser user) {
	}

	/** avatarUrl: 선수 프로필 사진 · 구단 로고 (헤더 표시, 8-6). 없으면 빠짐 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AuthUser(String displayName, String email, String provider, String discord, String avatarUrl) {
	}

	/** GET /api/auth/me — API.md 에 없던 주소. AuthTokens 에서 토큰만 뺀 모양 */
	public record Me(User.Role role, AuthUser user) {
	}

}
