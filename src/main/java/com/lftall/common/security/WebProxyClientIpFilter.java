package com.lftall.common.security;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 프론트(Vercel) 프록시 뒤의 실제 사용자 IP (8-6).
 * lftall.com 의 /api 요청은 Vercel 을 거쳐 와서 getRemoteAddr() 가 Vercel IP 가 됨.
 * lftall-web 미들웨어가 X-Lftall-Client-Ip (사용자 IP) 와 X-Lftall-Proxy-Key (비밀 키) 를 붙여 보내고,
 * 키가 WEB_PROXY_KEY 와 같을 때만 그 IP 를 getRemoteAddr() 로 씀. 키가 없거나 틀리면 헤더는 무시 (밖에서 꾸민 값 차단).
 * Spring Security 보다 먼저 돌아서 로그인 · 관리자 처리 기록이 모두 이 IP 를 봄.
 * getRemoteAddr() 가 실제 사용자 IP 로 믿을 만하면 요청에 REAL_IP 표시를 남김 (관리자 IP 기억용):
 * 키가 맞는 헤더가 왔거나, 키를 안 쓰는 로컬 개발. 운영에서 헤더 없이 온 요청(Vercel 서버 등)은 표시 없음
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class WebProxyClientIpFilter extends OncePerRequestFilter {

	static final String KEY_HEADER = "X-Lftall-Proxy-Key";
	static final String IP_HEADER = "X-Lftall-Client-Ip";

	/** 요청 속성 이름: 있으면 getRemoteAddr() 가 실제 사용자 IP */
	public static final String REAL_IP = "lftall.realClientIp";

	private static final Pattern IPV4 = Pattern.compile("((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");
	private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]{2,45}");

	private final byte[] key;

	public WebProxyClientIpFilter(@Value("${lftall.web-proxy-key:}") String key) {
		this.key = key == null || key.isBlank() ? null : key.trim().getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws ServletException, IOException {
		String ip = trustedClientIp(req);
		if (ip != null || key == null) {
			req.setAttribute(REAL_IP, Boolean.TRUE);
		}
		chain.doFilter(ip == null ? req : new HttpServletRequestWrapper(req) {
			@Override
			public String getRemoteAddr() {
				return ip;
			}

			@Override
			public String getRemoteHost() {
				return ip;
			}
		}, res);
	}

	/** 키가 맞고 IP 형식이면 그 IP (정리된 모양), 아니면 null */
	String trustedClientIp(HttpServletRequest req) {
		String given = req.getHeader(KEY_HEADER);
		if (key == null || given == null
				|| !MessageDigest.isEqual(key, given.trim().getBytes(StandardCharsets.UTF_8))) {
			return null;
		}
		return ipLiteral(req.getHeader(IP_HEADER));
	}

	/** IP 숫자 모양만 받음 (이름이면 DNS 를 찾으러 가므로 거름) */
	public static String ipLiteral(String v) {
		if (v == null) {
			return null;
		}
		String s = v.trim();
		boolean v4 = IPV4.matcher(s).matches();
		if (!v4 && !(s.contains(":") && IPV6.matcher(s).matches())) {
			return null;
		}
		try {
			return InetAddress.getByName(s).getHostAddress();
		}
		catch (UnknownHostException e) {
			return null;
		}
	}

}
