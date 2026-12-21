package com.lftall.common.security;

import java.io.IOException;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.lftall.auth.AccountRepository;
import com.lftall.auth.AuthCookies;
import com.lftall.auth.OAuthCookieRepository;
import com.lftall.auth.OAuthLoginHandler;
import com.lftall.auth.OAuthSignupService;
import com.lftall.auth.SessionAuthFilter;
import com.lftall.auth.SessionService;
import com.lftall.auth.UserRepository;
import com.lftall.discord.DiscordLinkService;
import com.lftall.site.AdminIps;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 인증 · 권한 규칙.
 * - 세션은 우리 sessions 표로 관리 → Spring 의 HttpSession 은 안 씀 (STATELESS)
 * - 관리자 API(/api/admin/**): 관리자가 아니면 로그인 여부와 상관없이 404 (주소가 있다는 것도 숨김)
 * - 그 밖: 로그인 안 했으면 401, 권한 없으면 403 — 모두 { code, message }
 * - 읽기(GET)는 일단 열어 두고, "내 것" 화면(GET …/me)은 컨트롤러에서 @PreAuthorize("isAuthenticated()") 로 막음
 */
@Configuration
@EnableMethodSecurity // @PreAuthorize 켜기
public class SecurityConfig {

	@Bean
	SecurityFilterChain api(HttpSecurity http, SessionService sessions, OAuthLoginHandler oauth,
			OAuthCookieRepository oauthCookies, AdminIps adminIps) throws Exception {
		http
				// CSRF: 쿠키가 SameSite=Lax 라 다른 사이트의 POST 에는 안 실림 + CORS 로 origin 제한
				.csrf(c -> c.disable())
				.cors(c -> {
				})
				.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.formLogin(f -> f.disable())
				.httpBasic(b -> b.disable())
				.logout(l -> l.disable())
				.requestCache(r -> r.disable())
				.addFilterBefore(new SessionAuthFilter(sessions, adminIps), AnonymousAuthenticationFilter.class)
				// 구글 · 디스코드: 시작 GET /oauth2/authorization/{google|discord}?next=…
				//                   콜백 GET /login/oauth2/code/{google|discord} (Spring 기본 주소)
				.oauth2Login(o -> o
						.authorizationEndpoint(a -> a.authorizationRequestRepository(oauthCookies))
						.successHandler(oauth)
						.failureHandler(oauth))
				.authorizeHttpRequests(a -> a
						.requestMatchers("/api/admin/**").hasRole("ADMIN")
						.requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/signup", "/api/auth/signup/code", "/api/auth/oauth/signup", "/api/auth/refresh",
								"/api/auth/logout", "/api/auth/password/forgot", "/api/auth/password/reset", "/api/auth/admin/login", "/api/auth/admin/verify",
								"/api/auth/admin/invite/accept", "/api/visits", "/api/client-errors",
								"/api/postings/*/applications/guest", "/api/uploads/guest").permitAll() // 비회원 지원 (#231)
						.requestMatchers("/actuator/health", "/error", "/oauth2/**", "/login/oauth2/**").permitAll()
						.requestMatchers(HttpMethod.GET, "/api/**").permitAll()
						.anyRequest().authenticated())
				.exceptionHandling(e -> e
						.authenticationEntryPoint((req, res, ex) -> deny(req, res, 401, "UNAUTHORIZED", "로그인이 필요합니다"))
						.accessDeniedHandler((req, res, ex) -> deny(req, res, 403, "FORBIDDEN", "권한이 없습니다")));
		return http.build();
	}

	/** 관리자 주소면 401 · 403 대신 404 */
	private static void deny(HttpServletRequest req, HttpServletResponse res, int status, String code, String message)
			throws IOException {
		if (req.getRequestURI().startsWith("/api/admin")) {
			status = 404;
			code = "NOT_FOUND";
			message = "찾을 수 없습니다";
		}
		res.setStatus(status);
		res.setContentType(MediaType.APPLICATION_JSON_VALUE);
		res.setCharacterEncoding("UTF-8");
		res.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
	}

	@Bean
	OAuthCookieRepository oauthCookieRepository(@Value("${lftall.auth.oauth-cookie-secret:}") String secret,
			@Value("${lftall.auth.cookie-secure:true}") boolean secure) {
		return new OAuthCookieRepository(secret, secure);
	}

	@Bean
	OAuthLoginHandler oauthLoginHandler(UserRepository users, SessionService sessions, AuthCookies cookies,
			OAuthCookieRepository oauthCookies, AccountRepository accounts, TransactionTemplate tx,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl, OAuth2AuthorizedClientService clients,
			DiscordLinkService discord, OAuthSignupService signups) {
		return new OAuthLoginHandler(users, sessions, cookies, oauthCookies, accounts, tx, webUrl, clients, discord, signups);
	}

	/** 프론트 주소에서만 쿠키 포함 요청 허용 (여러 개면 쉼표로) */
	@Bean
	CorsConfigurationSource corsConfigurationSource(
			@Value("${lftall.web-origins:http://localhost:3000}") List<String> origins) {
		CorsConfiguration c = new CorsConfiguration();
		c.setAllowedOrigins(origins);
		c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		c.setAllowedHeaders(List.of("Content-Type", "Authorization"));
		c.setAllowCredentials(true);
		c.setMaxAge(3600L);
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/api/**", c);
		return source;
	}

	/** 비밀번호 해시 — 기본 bcrypt, 저장값 앞에 {bcrypt} 가 붙어서 나중에 방식을 바꿔도 옛 해시가 동작 */
	@Bean
	PasswordEncoder passwordEncoder() {
		return PasswordEncoderFactories.createDelegatingPasswordEncoder();
	}

}
