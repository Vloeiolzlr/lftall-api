package com.lftall.auth;

import java.io.IOException;
import java.util.List;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 요청마다 세션 토큰(쿠키 또는 Bearer)을 확인해서 로그인한 사람을 SecurityContext 에 넣습니다.
 * 토큰이 없거나 틀리면 그냥 비로그인으로 통과 → 막을지는 SecurityConfig · @PreAuthorize 가 정함.
 * ※ @Component 로 만들지 않음 — 그러면 Boot 가 서블릿 필터로 한 번 더 등록함. SecurityConfig 에서 new 로 넣습니다.
 */
public class SessionAuthFilter extends OncePerRequestFilter {

	private final SessionService sessions;

	public SessionAuthFilter(SessionService sessions) {
		this.sessions = sessions;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws ServletException, IOException {
		AuthCookies.token(req)
				.flatMap(sessions::resolve)
				.ifPresent(s -> {
					// principal = AuthSession → 컨트롤러에서 @AuthenticationPrincipal AuthSession me 로 받음
					var auth = new UsernamePasswordAuthenticationToken(s, null,
							List.of(new SimpleGrantedAuthority("ROLE_" + s.role().name())));
					SecurityContextHolder.getContext().setAuthentication(auth);
				});
		chain.doFilter(req, res);
	}

}
