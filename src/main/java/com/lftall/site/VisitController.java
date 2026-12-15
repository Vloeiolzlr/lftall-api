package com.lftall.site;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;

/**
 * POST /api/visits { path, tab?, seq?, ref?, event?, vid? } → 204 (#98, #173, #189). 로그인 없이 (SecurityConfig 허용), 웹이 화면을 열 때마다 navigator.sendBeacon.
 * - path 만 오면 예전처럼 방문자 수만 셈 (#98)
 * - tab · seq 가 같이 오면 방문 흐름(site_pageviews)에도 남김 (#173). event 가 있으면 방문자 수는 안 셈
 * - 관리자 계정이나 관리자 IP(AdminIps)면 아무것도 안 남김 (#195)
 * 세었는지와 상관없이 항상 204 (봇인지 알려 주지 않음). IP 는 운영에서 WebProxyClientIpFilter 가 실제 방문자 IP 로 바꿔 둠
 */
@RestController
public class VisitController {

	/**
	 * @param path  화면 주소 (/en 포함 그대로)
	 * @param tab   탭 무작위 id (uuid)
	 * @param seq   탭 안에서 몇 번째 (1부터)
	 * @param ref   들어온 곳 전체 주소 (첫 화면만, 서버는 도메인만 저장)
	 * @param event SIGNUP_DONE · APPLY_OPEN · APPLY_DONE · LEAVE (화면 열기면 없음. LEAVE = 탭을 닫거나 숨김, 머문 시간용)
	 * @param vid   브라우저 익명 ID (uuid, localStorage). 추적 거부 브라우저는 안 보냄. 서버는 해시만 저장
	 */
	public record VisitRequest(String path, String tab, Integer seq, String ref, String event, String vid) {
	}

	private final VisitService visits;
	private final AdminIps adminIps;

	public VisitController(VisitService visits, AdminIps adminIps) {
		this.visits = visits;
		this.adminIps = adminIps;
	}

	@PostMapping("/api/visits")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void visit(@RequestBody(required = false) VisitRequest body, @AuthenticationPrincipal AuthSession me,
			HttpServletRequest req) {
		if (adminIps.skip(me)) {
			return; // 운영자가 둘러본 건 빼요
		}
		VisitRequest b = body == null ? new VisitRequest(null, null, null, null, null, null) : body;
		String ua = req.getHeader("User-Agent");
		if (b.event() == null) {
			visits.record(b.path(), req.getRemoteAddr(), ua);
		}
		visits.recordPageview(b, ua, me);
	}

}
