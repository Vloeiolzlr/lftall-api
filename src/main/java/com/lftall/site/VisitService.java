package com.lftall.site;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.site.VisitController.VisitRequest;

/**
 * 사이트 방문자 세기 (#98). 웹이 화면을 열 때마다 POST /api/visits 로 알려 줌.
 * - 하루(한국 날짜) 같은 사람 = 같은 visitor → 방문자 1명, views 만 +1
 * - visitor = sha256(그날 무작위 값 + IP + User-Agent). IP · UA 원문은 저장 안 함
 * - 무작위 값은 날짜마다 DB 에 하나 (앱이 2개여도 같은 값), 지난 날 값은 VisitPurgeJob 이 지움
 * - 봇 · 빈 User-Agent · /admin 화면은 안 셈
 * 방문 흐름 (#173): tab · seq 가 오면 site_pageviews 에 화면 하나씩 남김 (관리자 계정 · 봇 · /admin 제외)
 * 재방문 (#189): vid(브라우저 익명 ID)가 오면 sha256(서버 키 + vid) 를 visitor 로 같이 남김. vid 원문은 저장 안 함
 */
@Service
public class VisitService {

	static final ZoneId OFFICE = ZoneId.of("Asia/Seoul");

	/** 방문 기록을 남겨 두는 기간 (대시보드는 30일만 씀) */
	static final int KEEP_DAYS = 400;

	private static final Pattern BOT = Pattern.compile(
			"(?i)bot|crawl|spider|slurp|preview|headless|lighthouse|facebookexternalhit|curl|wget|python|java/|okhttp|go-http");

	/** 받는 event (그 외는 무시) */
	static final Set<String> EVENTS = Set.of("SIGNUP_DONE", "APPLY_OPEN", "APPLY_DONE", "LEAVE");

	/** uuid 또는 숫자 조각 → :id */
	private static final Pattern ID_SEGMENT = Pattern.compile(
			"(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|\\d+");

	/** 우리 사이트 도메인 (들어온 곳에서 뺌) */
	private static final Set<String> OWN_HOSTS = Set.of("lftall.com", "localhost");

	private static final int MAX_PATH = 200;

	private final JdbcTemplate jdbc;
	private final SecureRandom random = new SecureRandom();

	/** 오늘 무작위 값 (날짜가 바뀌면 다시 읽음) */
	private volatile Salt salt;

	/** 재방문용 서버 키 (한 번 읽으면 계속 씀) */
	private volatile byte[] visitorKey;

	private record Salt(LocalDate day, byte[] value) {
	}

	public VisitService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 센 경우 true (봇 · 관리자 화면은 false) */
	public boolean record(String path, String ip, String userAgent) {
		if (isBot(userAgent) || isAdminPath(path)) {
			return false;
		}
		LocalDate today = LocalDate.now(OFFICE);
		byte[] visitor = sha256(saltOf(today), (ip == null ? "" : ip) + "\n" + userAgent);
		jdbc.update("""
				INSERT INTO site_visits (day, visitor) VALUES (?, ?)
				ON CONFLICT (day, visitor) DO UPDATE SET views = site_visits.views + 1""", today, visitor);
		return true;
	}

	/** 방문 흐름 한 줄 남김 (#173). 남긴 경우 true. 형식이 틀리면 조용히 무시 */
	public boolean recordPageview(VisitRequest req, String userAgent, AuthSession me) {
		if (isBot(userAgent) || req.path() == null || isAdminPath(req.path())) {
			return false;
		}
		if (me != null && me.role() == User.Role.ADMIN) {
			return false; // 운영자가 둘러본 건 빼요
		}
		UUID tab = parseUuid(req.tab());
		Integer seq = req.seq();
		if (tab == null || seq == null || seq < 1 || seq > 10_000) {
			return false;
		}
		String event = req.event();
		if (event != null && !EVENTS.contains(event)) {
			return false;
		}
		Page page = normalize(req.path());
		if (page == null) {
			return false;
		}
		UUID vid = parseUuid(req.vid());
		byte[] visitor = vid == null ? null : sha256(visitorKey(), vid.toString());
		jdbc.update("""
				INSERT INTO site_pageviews (tab, seq, path, event, ref_host, locale, logged_in, visitor)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
				tab, seq, page.path(), event, refHost(req.ref()), page.locale(), me != null, visitor);
		return true;
	}

	/** 정리된 경로 + 언어 */
	record Page(String path, String locale) {
	}

	/** /en/players/0193… → (/players/:id, en). 쿼리 · # 은 버림. 너무 길거나 / 로 시작 안 하면 null */
	static Page normalize(String raw) {
		String p = raw;
		int cut = indexOfAny(p, '?', '#');
		if (cut >= 0) {
			p = p.substring(0, cut);
		}
		if (!p.startsWith("/") || p.length() > MAX_PATH) {
			return null;
		}
		String locale = "ko";
		if (p.equals("/en") || p.startsWith("/en/")) {
			locale = "en";
			p = p.length() == 3 ? "/" : p.substring(3);
		}
		StringBuilder out = new StringBuilder();
		for (String seg : p.split("/")) {
			if (seg.isEmpty()) {
				continue;
			}
			out.append('/').append(ID_SEGMENT.matcher(seg).matches() ? ":id" : seg);
		}
		return new Page(out.isEmpty() ? "/" : out.toString(), locale);
	}

	/** https://www.google.com/search?q=… → google.com. 우리 사이트 · 이상한 값 → null */
	static String refHost(String ref) {
		if (ref == null || ref.isBlank() || ref.length() > 2000) {
			return null;
		}
		try {
			String host = URI.create(ref.trim()).getHost();
			if (host == null) {
				return null;
			}
			host = host.toLowerCase(Locale.ROOT);
			if (host.startsWith("www.")) {
				host = host.substring(4);
			}
			if (OWN_HOSTS.contains(host) || host.endsWith(".lftall.com") || host.endsWith(".vercel.app")
					|| host.length() > 100) {
				return null;
			}
			return host;
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** 지난 날 무작위 값 · 오래된 방문 기록 삭제 [값, 기록] */
	public int[] purge() {
		LocalDate today = LocalDate.now(OFFICE);
		int salts = jdbc.update("DELETE FROM site_visit_salts WHERE day < ?", today);
		int visits = jdbc.update("DELETE FROM site_visits WHERE day < ?", today.minusDays(KEEP_DAYS));
		return new int[] { salts, visits };
	}

	private static boolean isBot(String userAgent) {
		return userAgent == null || userAgent.isBlank() || BOT.matcher(userAgent).find();
	}

	private static boolean isAdminPath(String path) {
		return path != null && (path.equals("/admin") || path.startsWith("/admin/"));
	}

	private static int indexOfAny(String s, char a, char b) {
		int i = s.indexOf(a);
		int j = s.indexOf(b);
		return i < 0 ? j : (j < 0 ? i : Math.min(i, j));
	}

	private static UUID parseUuid(String s) {
		if (s == null || s.length() != 36) {
			return null;
		}
		try {
			return UUID.fromString(s);
		}
		catch (IllegalArgumentException e) {
			return null;
		}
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

	/** 서버 키: 없으면 무작위로 만들어 저장 (앱이 2개여도 같은 값) */
	private byte[] visitorKey() {
		byte[] k = visitorKey;
		if (k != null) {
			return k;
		}
		byte[] fresh = new byte[32];
		random.nextBytes(fresh);
		jdbc.update("INSERT INTO site_visitor_key (id, key) VALUES (1, ?) ON CONFLICT (id) DO NOTHING", fresh);
		k = jdbc.queryForObject("SELECT key FROM site_visitor_key WHERE id = 1", byte[].class);
		visitorKey = k;
		return k;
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
