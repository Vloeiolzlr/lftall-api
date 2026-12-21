package com.lftall.common.error;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.site.VisitService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 웹 화면 에러 보고 (#158). 웹 error.tsx · global-error.tsx 가 보냄 → #웹-에러 디스코드 채널.
 * 로그인 없이 열린 주소라 IP 당 10분에 5건까지만 받고(넘으면 조용히 버림), 나머지는 ErrorAlerter 가 묶고 상한을 둠.
 * 응답은 늘 204 (브라우저는 결과를 안 봄)
 * 누가 겪었나 (#ISSUE): 로그인했으면 회원, 아니면 vid(익명 방문자 ID)를 방문 통계와 같은 방식으로 섞은 값 앞 4자리.
 * 회원이면 vid 는 안 씀 (방문자 ID 를 회원 정보와 연결하지 않음 — 개인정보처리방침 7항)
 */
@RestController
public class ClientErrorController {

	static final int PER_IP = 5;
	static final Duration IP_WINDOW = Duration.ofMinutes(10);

	/** kind = PAGE(error.tsx) · GLOBAL(global-error.tsx), path = 쿼리 뺀 페이지 주소, vid = 익명 방문자 ID (없을 수 있음) */
	public record ClientError(String kind, String message, String digest, String path, String vid) {
	}

	private record Hits(Instant start, int count) {
	}

	private final ErrorAlerter alerter;
	private final VisitService visits;
	private final Map<String, Hits> hits = new ConcurrentHashMap<>();

	public ClientErrorController(ErrorAlerter alerter, VisitService visits) {
		this.alerter = alerter;
		this.visits = visits;
	}

	@PostMapping("/api/client-errors")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void report(@RequestBody ClientError body, HttpServletRequest req, @AuthenticationPrincipal AuthSession me) {
		if (body == null || !allow(req.getRemoteAddr())) {
			return;
		}
		String kind = "GLOBAL".equals(body.kind()) ? "GLOBAL" : "PAGE";
		String path = body.path() == null ? "" : body.path().split("[?#]", 2)[0];
		alerter.web(kind, body.message(), body.digest(), path, browser(req.getHeader(HttpHeaders.USER_AGENT)),
				me == null ? null : me.userId(), me == null ? visitorTag(body.vid()) : null);
	}

	/** 방문자 표시 4자리. 형식이 틀리거나 서버 키를 못 읽으면 null (그냥 「비회원」) */
	private String visitorTag(String vid) {
		try {
			return visits.visitorTag(vid);
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	private boolean allow(String ip) {
		Instant now = Instant.now();
		if (hits.size() > 10_000) {
			hits.values().removeIf(h -> h.start().plus(IP_WINDOW).isBefore(now));
		}
		Hits h = hits.compute(ip == null ? "?" : ip, (k, old) -> old == null || old.start().plus(IP_WINDOW).isBefore(now)
				? new Hits(now, 1) : new Hits(old.start(), old.count() + 1));
		return h.count() <= PER_IP;
	}

	/** User-Agent → "Chrome 131 / Windows" 처럼 짧게 (모르면 앞 80자) */
	static String browser(String ua) {
		if (ua == null || ua.isBlank()) {
			return null;
		}
		String name = find(ua, "Edg/", "Edge", find(ua, "SamsungBrowser/", "Samsung", find(ua, "Whale/", "Whale",
				find(ua, "Firefox/", "Firefox", find(ua, "Chrome/", "Chrome", find(ua, "Version/", "Safari", null))))));
		String os = ua.contains("Android") ? "Android" : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
				: ua.contains("Windows") ? "Windows" : ua.contains("Mac OS") ? "macOS" : ua.contains("Linux") ? "Linux" : null;
		if (name == null || os == null) {
			return ua.length() > 80 ? ua.substring(0, 80) : ua;
		}
		return name + " / " + os;
	}

	/** ua 에 token 이 있으면 "이름 버전(앞자리)", 없으면 otherwise */
	private static String find(String ua, String token, String label, String otherwise) {
		int i = ua.indexOf(token);
		if (i < 0) {
			return otherwise;
		}
		String rest = ua.substring(i + token.length());
		String major = rest.split("[.\\s;)]", 2)[0];
		return label + " " + major;
	}

}
