package com.lftall.site;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/**
 * POST /api/visits { path } → 204 (#98). 로그인 없이 (SecurityConfig 허용), 웹이 화면을 열 때마다 navigator.sendBeacon.
 * 세었는지와 상관없이 항상 204 (봇인지 알려 주지 않음). IP 는 운영에서 WebProxyClientIpFilter 가 실제 방문자 IP 로 바꿔 둠
 */
@RestController
public class VisitController {

	public record VisitRequest(String path) {
	}

	private final VisitService visits;

	public VisitController(VisitService visits) {
		this.visits = visits;
	}

	@PostMapping("/api/visits")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void visit(@RequestBody(required = false) VisitRequest body, HttpServletRequest req) {
		visits.record(body == null ? null : body.path(), req.getRemoteAddr(), req.getHeader("User-Agent"));
	}

}
