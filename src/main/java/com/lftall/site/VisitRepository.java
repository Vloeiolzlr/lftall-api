package com.lftall.site;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 방문 기록 표 (site_visits · site_pageviews) + 그날 무작위 값 · 재방문 서버 키. 규칙은 VisitService 에 (#217) */
@Repository
public class VisitRepository {

	private final JdbcTemplate jdbc;

	public VisitRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 그날 그 방문자 +1 */
	public void countVisit(LocalDate day, byte[] visitor) {
		jdbc.update("""
				INSERT INTO site_visits (day, visitor) VALUES (?, ?)
				ON CONFLICT (day, visitor) DO UPDATE SET views = site_visits.views + 1""", day, visitor);
	}

	/** 방문 흐름 한 줄 (#173) */
	public void insertPageview(UUID tab, int seq, String path, String event, String refHost, String locale,
			boolean loggedIn, byte[] visitor) {
		jdbc.update("""
				INSERT INTO site_pageviews (tab, seq, path, event, ref_host, locale, logged_in, visitor)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
				tab, seq, path, event, refHost, locale, loggedIn, visitor);
	}

	/** 그날 무작위 값 — 없으면 fresh 를 넣고, 있는 값(먼저 넣은 쪽)을 돌려줌 */
	public byte[] salt(LocalDate day, byte[] fresh) {
		jdbc.update("INSERT INTO site_visit_salts (day, salt) VALUES (?, ?) ON CONFLICT (day) DO NOTHING", day, fresh);
		return jdbc.queryForObject("SELECT salt FROM site_visit_salts WHERE day = ?", byte[].class, day);
	}

	/** 서버 키 — 없으면 fresh 를 넣고, 있는 값을 돌려줌 (앱이 2개여도 같은 값) */
	public byte[] visitorKey(byte[] fresh) {
		jdbc.update("INSERT INTO site_visitor_key (id, key) VALUES (1, ?) ON CONFLICT (id) DO NOTHING", fresh);
		return jdbc.queryForObject("SELECT key FROM site_visitor_key WHERE id = 1", byte[].class);
	}

	public int deleteSaltsBefore(LocalDate day) {
		return jdbc.update("DELETE FROM site_visit_salts WHERE day < ?", day);
	}

	public int deleteVisitsBefore(LocalDate day) {
		return jdbc.update("DELETE FROM site_visits WHERE day < ?", day);
	}

}
