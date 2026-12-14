package com.lftall;

import org.springframework.jdbc.core.JdbcTemplate;

/** 테스트 도우미 — 구단 정보 폼을 저장한 것처럼 활동 지역만 채움. 공고는 이게 있어야 올라감 (#191) */
final class TestOrgs {

	private TestOrgs() {
	}

	/** 그 이메일로 가입한 구단 (선수면 아무 일 없음) */
	static void ready(JdbcTemplate jdbc, String email) {
		jdbc.update("""
				UPDATE orgs SET region = 'KR'
				 WHERE region IS NULL AND owner_user_id = (SELECT id FROM users WHERE email = ?)""", email);
	}

}
