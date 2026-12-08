package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;
import com.lftall.site.VisitFlowService;

import jakarta.servlet.http.Cookie;

// #173 통합 테스트: 방문 흐름 기록 (경로 정리 · 봇 · 관리자 제외) → 관리자 flow API (첫 화면 · 나간 화면 · 들어온 곳 · 퍼널)
// 방문 기록을 세므로 이 클래스만 쓰는 DB
@SpringBootTest(properties = "lftall.test.db=visitflow")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VisitPageviewFlowTest {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final String CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/141.0 Safari/537.36";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	VisitFlowService flowService;

	@Test
	void 방문_흐름_집계() throws Exception {
		String a = UUID.randomUUID().toString();
		String b = UUID.randomUUID().toString();
		String d = UUID.randomUUID().toString();

		// A: 구글 → 홈 → 선수 상세 → 가입 화면 → 가입 완료 (비로그인, 한국어)
		view(a, 1, "/?utm=x", "\"https://www.google.com/search?q=lftall\"", null, CHROME, null);
		view(a, 2, "/players/0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", null, null, CHROME, null);
		view(a, 3, "/signup", null, null, CHROME, null);
		view(a, 4, "/signup", null, "SIGNUP_DONE", CHROME, null);
		// B: 디스코드 → 영어 공고 상세 하나 → 지원 창 → 지원 완료 (화면은 하나라 바로 나간 방문)
		view(b, 1, "/en/postings/123", "\"https://discord.com/channels/1/2\"", null, CHROME, null);
		view(b, 2, "/en/postings/123", null, "APPLY_OPEN", CHROME, null);
		view(b, 3, "/en/postings/123", null, "APPLY_DONE", CHROME, null);
		// D: 1시간 전 대회 화면 하나 → 지금 홈 하나 = 30분 넘게 떨어져서 방문 2번
		jdbc.update("""
				INSERT INTO site_pageviews (at, tab, seq, path, locale, logged_in)
				VALUES (now() - interval '1 hour', ?::uuid, 1, '/tournaments', 'ko', false)""", d);
		view(d, 2, "/", null, null, CHROME, null);

		// 안 남는 것: 봇 · 이상한 tab · 모르는 event · /admin · 관리자 계정 · tab 없이 path 만 (#98 방식)
		view(UUID.randomUUID().toString(), 1, "/", null, null, "Mozilla/5.0 (compatible; Googlebot/2.1)", null);
		view("not-a-uuid", 1, "/", null, null, CHROME, null);
		view(UUID.randomUUID().toString(), 1, "/", null, "HACK", CHROME, null);
		view(UUID.randomUUID().toString(), 1, "/admin/members", null, null, CHROME, null);
		Cookie op = admin("flow-op@lftall.gg", "민지", "OPERATOR");
		view(UUID.randomUUID().toString(), 1, "/", null, null, CHROME, op);
		mvc.perform(post("/api/visits").contentType(MediaType.APPLICATION_JSON).content("{\"path\":\"/\"}")
				.header("User-Agent", CHROME)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews", Integer.class)).isEqualTo(9);
		// 저장된 모양: 경로 정리 · 쿼리 없음 · 도메인만
		assertThat(jdbc.queryForList("SELECT DISTINCT path FROM site_pageviews", String.class))
				.containsExactlyInAnyOrder("/", "/players/:id", "/signup", "/postings/:id", "/tournaments");
		assertThat(jdbc.queryForList("SELECT ref_host FROM site_pageviews WHERE ref_host IS NOT NULL", String.class))
				.containsExactlyInAnyOrder("google.com", "discord.com");
		assertThat(jdbc.queryForObject("SELECT locale FROM site_pageviews WHERE seq = 1 AND path = '/postings/:id'",
				String.class)).isEqualTo("en");

		// 관리자 flow (기본 최근 7일)
		String json = flow(op, "").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat((Integer) JsonPath.read(json, "$.visits")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(json, "$.views")).isEqualTo(6);
		assertThat((Integer) JsonPath.read(json, "$.bounces")).isEqualTo(3);
		assertThat(page(json, "/", "views")).isEqualTo(2);
		assertThat(page(json, "/", "entries")).isEqualTo(2);
		assertThat(page(json, "/", "exits")).isEqualTo(1);
		assertThat(page(json, "/signup", "exits")).isEqualTo(1);
		assertThat(page(json, "/signup", "entries")).isEqualTo(0);
		assertThat(page(json, "/postings/:id", "bounces")).isEqualTo(1);
		assertThat(page(json, "/tournaments", "bounces")).isEqualTo(1);
		List<Integer> google = JsonPath.read(json, "$.referrers[?(@.host=='google.com')].visits");
		assertThat(google).containsExactly(1);
		List<Integer> direct = JsonPath.read(json, "$.referrers[?(@.host==null)].visits");
		assertThat(direct).containsExactly(2);
		assertThat((Integer) JsonPath.read(json, "$.signup.visits")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(json, "$.signup.signupPage")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(json, "$.signup.done")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(json, "$.apply.postingPage")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(json, "$.apply.opened")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(json, "$.apply.done")).isEqualTo(1);

		// 거르기: 로그인 방문은 없음 · 영어는 B 하나
		assertThat((Integer) JsonPath.read(flow(op, "?loggedIn=true").andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString(), "$.visits")).isZero();
		String en = flow(op, "?locale=en").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat((Integer) JsonPath.read(en, "$.visits")).isEqualTo(1);
		assertThat((List<?>) JsonPath.read(en, "$.pages")).hasSize(1);

		// 오래된 기간: 지난 날 합계가 화면 표에 더해지고, 들어온 곳 · 퍼널은 최근 90일만 (rawFrom)
		LocalDate today = LocalDate.now(KST);
		jdbc.update("""
				INSERT INTO site_page_daily (day, path, locale, logged_in, views, entries, exits, bounces)
				VALUES (?, '/', 'ko', false, 5, 5, 5, 5)""", today.minusDays(100));
		String old = flow(op, "?from=" + today.minusDays(120) + "&to=" + today).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString();
		assertThat(page(old, "/", "views")).isEqualTo(7);
		assertThat((Integer) JsonPath.read(old, "$.visits")).isEqualTo(9);
		assertThat((String) JsonPath.read(old, "$.rawFrom")).isEqualTo(today.minusDays(89).toString());
		assertThat((Integer) JsonPath.read(old, "$.signup.visits")).isEqualTo(4);

		// 정리 job: 90일 지난 원본 → 날짜별 합계에 더하고 원본 삭제, 최근 원본은 그대로
		String old1 = UUID.randomUUID().toString();
		jdbc.update("""
				INSERT INTO site_pageviews (at, tab, seq, path, locale, logged_in) VALUES
				  (now() - interval '100 days', ?::uuid, 1, '/', 'ko', false),
				  (now() - interval '100 days' + interval '1 minute', ?::uuid, 2, '/players/:id', 'ko', false)""",
				old1, old1);
		assertThat(flowService.rollup()).containsExactly(2, 2);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews", Integer.class)).isEqualTo(9);
		assertThat(jdbc.queryForList("""
				SELECT views || '/' || entries || '/' || exits || '/' || bounces FROM site_page_daily
				WHERE day = ? ORDER BY path""", String.class, today.minusDays(100)))
				.containsExactly("6/6/5/5", "1/0/1/0");
		assertThat(flowService.rollup()).containsExactly(0, 0);

		// 실패: 틀린 locale · 거꾸로 된 기간 400, 비로그인 · 일반 회원 404
		flow(op, "?locale=jp").andExpect(status().isBadRequest());
		flow(op, "?from=" + today + "&to=" + today.minusDays(1)).andExpect(status().isBadRequest());
		mvc.perform(get("/api/admin/visits/flow")).andExpect(status().isNotFound());
	}

	private void view(String tab, int seq, String path, String refJson, String event, String ua, Cookie cookie)
			throws Exception {
		String body = "{\"path\":\"" + path + "\",\"tab\":\"" + tab + "\",\"seq\":" + seq
				+ (refJson == null ? "" : ",\"ref\":" + refJson)
				+ (event == null ? "" : ",\"event\":\"" + event + "\"") + "}";
		var req = post("/api/visits").contentType(MediaType.APPLICATION_JSON).content(body).header("User-Agent", ua);
		if (cookie != null) {
			req.cookie(cookie);
		}
		mvc.perform(req).andExpect(status().isNoContent());
	}

	private ResultActions flow(Cookie cookie, String query) throws Exception {
		return mvc.perform(get("/api/admin/visits/flow" + query).cookie(cookie));
	}

	private static int page(String json, String path, String field) {
		List<Integer> v = JsonPath.read(json, "$.pages[?(@.path=='" + path + "')]." + field);
		assertThat(v).as(path + " " + field).hasSize(1);
		return v.get(0);
	}

	private Cookie admin(String email, String name, String level) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, ?, 'ACTIVE', ?, now())""", userId, name, email, level, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
