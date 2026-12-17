package com.lftall.site;

import org.springframework.stereotype.Component;

import com.lftall.auth.SessionService.AuthSession;

/**
 * 상세 화면 조회수 +1 규칙 한 곳 (#209) — 선수 프로필 · 공고 · 클랜 모집 · 대회가 같이 씀.
 * 주인이 본 것, 관리자 계정 · 최근 관리자 IP 로 본 것은 안 셈 (#195)
 */
@Component
public class ViewCounter {

	private final AdminIps adminIps;

	public ViewCounter(AdminIps adminIps) {
		this.adminIps = adminIps;
	}

	/** 셀 요청이면 increment 를 부르고 true (화면에 보낼 숫자도 +1 하라는 뜻), 아니면 아무것도 안 하고 false */
	public boolean count(AuthSession viewer, boolean owner, Runnable increment) {
		if (owner || adminIps.skip(viewer)) {
			return false;
		}
		increment.run();
		return true;
	}

}
