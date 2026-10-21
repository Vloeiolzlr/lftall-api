package com.lftall.site;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 사이트 방문자 세기 (#98). 웹이 화면을 열 때마다 POST /api/visits 로 알려 줌.
 * - 하루(한국 날짜) 같은 사람 = 같은 visitor → 방문자 1명, views 만 +1
 * - visitor = sha256(그날 무작위 값 + IP + User-Agent). IP · UA 원문은 저장 안 함
 * - 무작위 값은 날짜마다 DB 에 하나 (앱이 2개여도 같은 값), 지난 날 값은 VisitPurgeJob 이 지움
 * - 봇 · 빈 User-Agent · /admin 화면은 안 셈
 */
@Service
public class VisitService {

	static final ZoneId OFFICE = ZoneId.of("Asia/Seoul");

	/** 방문 기록을 남겨 두는 기간 (대시보드는 30일만 씀) */
	static final int KEEP_DAYS = 400;

	private static final Pattern BOT = Pattern.compile(
			"(?i)bot|crawl|spider|slurp|preview|headless|lighthouse|facebookexternalhit|curl|wget|python|java/|okhttp|go-http");

	private final JdbcTemplate jdbc;
	private final SecureRandom random = new SecureRandom();

	/** 오늘 무작위 값 (날짜가 바뀌면 다시 읽음) */
	private volatile Salt salt;

	private record Salt(LocalDate day, byte[] value) {
	}

	public VisitService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 센 경우 true (봇 · 관리자 화면은 false) */
	public boolean record(String path, String ip, String userAgent) {
		if (userAgent == null || userAgent.isBlank() || BOT.matcher(userAgent).find()) {
			return false;
		}
		if (path != null && (path.equals("/admin") || path.startsWith("/admin/"))) {
			return false;
		}
		LocalDate today = LocalDate.now(OFFICE);
		byte[] visitor = sha256(saltOf(today), (ip == null ? "" : ip) + "\n" + userAgent);
		jdbc.update("""
				INSERT INTO site_visits (day, visitor) VALUES (?, ?)
				ON CONFLICT (day, visitor) DO UPDATE SET views = site_visits.views + 1""", today, visitor);
		return true;
	}

	/** 지난 날 무작위 값 · 오래된 방문 기록 삭제 [값, 기록] */
	public int[] purge() {
		LocalDate today = LocalDate.now(OFFICE);
		int salts = jdbc.update("DELETE FROM site_visit_salts WHERE day < ?", today);
		int visits = jdbc.update("DELETE FROM site_visits WHERE day < ?", today.minusDays(KEEP_DAYS));
		return new int[] { salts, visits };
	}

	private byte[] saltOf(LocalDate day) {
		Salt s = salt;
		if (s != null && s.day().equals(day)) {
			return s.value();
		}
		byte[] fresh = new byte[32];
		random.nextBytes(fresh);
		jdbc.update("INSERT INTO site_visit_salts (day, salt) VALUES (?, ?) ON CONFLICT (day) DO NOTHING", day, fresh);
		byte[] value = jdbc.queryForObject("SELECT salt FROM site_visit_salts WHERE day = ?", byte[].class, day);
		salt = new Salt(day, value);
		return value;
	}

	private static byte[] sha256(byte[] salt, String text) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update(salt);
			return md.digest(text.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
