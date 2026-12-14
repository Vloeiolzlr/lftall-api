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

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;
import com.lftall.site.VisitFlowService;

import jakarta.servlet.http.Cookie;

// #189 통합 테스트: 익명 ID(vid) 해시 저장 · LEAVE 로 머문 시간 · 순 방문자 · 재방문 · 월별 숫자
// 방문 기록을 세므로 이 클래스만 쓰는 DB
@SpringBootTest(properties = "lftall.test.db=visitretention")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VisitRetentionFlowTest {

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
	void 세션_시간_재방문() throws Exception {
		String vidA = UUID.randomUUID().toString();
		String vidB = UUID.randomUUID().toString();
		String tabA = UUID.randomUUID().toString();
		String tabB = UUID.randomUUID().toString();
		String tabC = UUID.randomUUID().toString();

		// A: 오늘 화면 2개 + LEAVE (vid 있음)
		view(tabA, 1, "/", null, vidA);
		view(tabA, 2, "/players", null, vidA);
		view(tabA, 2, "/players", "LEAVE", vidA);
		// B: 오늘 화면 1개 (vid 있음), C: 추적 거부라 vid 없음
		view(tabB, 1, "/postings", null, vidB);
		view(tabC, 1, "/", null, null);
		// 이상한 vid 는 ID 없이 남음
		view(UUID.randomUUID().toString(), 1, "/", null, "not-a-uuid");

		// 저장: vid 원문 없음, 해시 32바이트, 같은 vid = 같은 해시
		assertThat(jdbc.queryForObject("SELECT count(DISTINCT visitor) FROM site_pageviews", Integer.class))
				.isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews WHERE visitor IS NULL", Integer.class))
				.isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT max(length(visitor)) FROM site_pageviews", Integer.class))
				.isEqualTo(32);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews WHERE encode(visitor, 'escape') LIKE ?",
				Integer.class, "%" + vidA + "%")).isZero();

		// A 의 기록을 1분 · 3분 전으로 당겨서 머문 시간을 만듦 (첫 화면 3분 전 ~ LEAVE 지금 = 180초)
		jdbc.update("UPDATE site_pageviews SET at = now() - interval '3 minutes' WHERE tab = ?::uuid AND seq = 1", tabA);
		jdbc.update("""
				UPDATE site_pageviews SET at = now() - interval '1 minute'
				WHERE tab = ?::uuid AND seq = 2 AND event IS NULL""", tabA);
		// B 는 5일 전에도 왔음 → 재방문. 기간 밖(지난 주) 원본이라도 최근 90일이면 셈
		jdbc.update("""
				INSERT INTO site_pageviews (at, tab, seq, path, locale, logged_in, visitor)
				SELECT now() - interval '5 days', ?::uuid, 1, '/', 'ko', false, visitor
				FROM site_pageviews WHERE tab = ?::uuid LIMIT 1""", UUID.randomUUID().toString(), tabB);
		// LEAVE 만 있는 방문 (30분 넘게 지나서 온 신호) 은 방문으로 안 셈
		jdbc.update("""
				INSERT INTO site_pageviews (at, tab, seq, path, event, locale, logged_in)
				VALUES (now() - interval '2 hours', ?::uuid, 9, '/', 'LEAVE', 'ko', false)""",
				UUID.randomUUID().toString());

		Cookie op = admin("ret-op@lftall.gg", "민지", "OPERATOR");
		LocalDate today = LocalDate.now(KST);
		String json = mvc.perform(get("/api/admin/visits/flow?from=" + today + "&to=" + today).cookie(op))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat((Integer) JsonPath.read(json, "$.visits")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(json, "$.views")).isEqualTo(5); // LEAVE 는 조회 아님
		assertThat((Integer) JsonPath.read(json, "$.signup.visits")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(json, "$.engagement.visits")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(json, "$.engagement.views")).isEqualTo(5);
		assertThat(((Number) JsonPath.read(json, "$.engagement.durationSec")).longValue()).isBetween(179L, 181L);
		assertThat((Integer) JsonPath.read(json, "$.engagement.visitors")).isEqualTo(2);
		assertThat((Integer) JsonPath.read(json, "$.engagement.returning")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(json, "$.engagement.visitorViews")).isEqualTo(3);
		assertThat(((Number) JsonPath.read(json, "$.engagement.visitorDurationSec")).longValue()).isBetween(179L, 181L);

		// 거르기: 로그인 방문은 없음
		String in = mvc.perform(get("/api/admin/visits/flow?loggedIn=true").cookie(op)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		assertThat((Integer) JsonPath.read(in, "$.engagement.visitors")).isZero();

		// months: 이번 달 실시간이 맨 앞, 저장된 지난 달이 이어짐
		LocalDate thisMonth = today.withDayOfMonth(1);
		jdbc.update("""
				INSERT INTO site_visitor_monthly (month, visitors, returners, visits, views, duration_sec)
				VALUES (?, 10, 4, 20, 50, 3000)""", thisMonth.minusMonths(1));
		String m = mvc.perform(get("/api/admin/visits/flow").cookie(op)).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString();
		List<String> months = JsonPath.read(m, "$.months[*].month");
		assertThat(months).containsExactly(thisMonth.toString(), thisMonth.minusMonths(1).toString());
		assertThat((Integer) JsonPath.read(m, "$.months[0].visitors")).isEqualTo(2);
		assertThat((Integer) JsonPath.read(m, "$.months[1].returning")).isEqualTo(4);

		// 지난 달이 이미 있으면 job 은 그대로 둠
		assertThat(flowService.saveLastMonth()).isFalse();
		jdbc.update("DELETE FROM site_visitor_monthly");
		assertThat(flowService.saveLastMonth()).isTrue();
		assertThat(flowService.saveLastMonth()).isFalse();

		// 실패: 비로그인 404
		mvc.perform(get("/api/admin/visits/flow")).andExpect(status().isNotFound());
	}

	private void view(String tab, int seq, String path, String event, String vid) throws Exception {
		String body = "{\"path\":\"" + path + "\",\"tab\":\"" + tab + "\",\"seq\":" + seq
				+ (event == null ? "" : ",\"event\":\"" + event + "\"")
				+ (vid == null ? "" : ",\"vid\":\"" + vid + "\"") + "}";
		mvc.perform(post("/api/visits").contentType(MediaType.APPLICATION_JSON).content(body).header("User-Agent", CHROME))
				.andExpect(status().isNoContent());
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
