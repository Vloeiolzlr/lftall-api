package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.hamcrest.Matchers;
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
import com.lftall.ops.TrafficCounter;
import com.lftall.ops.TrafficJob;
import com.lftall.ops.UsageFetcher;
import com.lftall.ops.UsageRepository;

import jakarta.servlet.http.Cookie;

// #183 관리자 서버 상태: 요청 수 세기 → 1시간마다 DB 에 더하기 → 서버 · DB · 요청 · 예약 작업 · 바깥 사용량 · 경고
// 요청 수를 세므로 이 클래스만 쓰는 DB
@SpringBootTest(properties = "lftall.test.db=serverstatus")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ServerStatusFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	TrafficCounter counter;

	@Autowired
	TrafficJob trafficJob;

	@Autowired
	UsageRepository usage;

	@Test
	void 관리자는_서버_상태를_한눈에_봄() throws Exception {
		Instant twoHoursAgo = Instant.now().minus(2, ChronoUnit.HOURS);
		// 지난 시간: 느린 API 6번 (1번은 500) + 없는 주소 404
		for (int i = 0; i < 6; i++) {
			counter.record(twoHoursAgo, "GET", "/api/test/slow", i == 0 ? 500 : 200, 900);
		}
		counter.record(twoHoursAgo, "GET", TrafficCounter.UNMATCHED, 404, 1);
		trafficJob.flush();
		// 같은 시간을 한 번 더 (다른 서버 · 재시작 전 값) → 더해짐
		counter.record(twoHoursAgo, "GET", "/api/test/slow", 200, 3000);
		trafficJob.flush();
		Timestamp hour = Timestamp.from(twoHoursAgo.truncatedTo(ChronoUnit.HOURS));
		assertThat(jdbc.queryForList("SELECT requests, client_errors, server_errors FROM traffic_hourly WHERE hour_at = ?",
				hour)).singleElement().satisfies(r -> {
					assertThat(r.get("requests")).isEqualTo(8L);
					assertThat(r.get("client_errors")).isEqualTo(1L);
					assertThat(r.get("server_errors")).isEqualTo(1L);
				});
		assertThat(jdbc.queryForObject("""
				SELECT max_ms FROM traffic_route_hourly WHERE hour_at = ? AND route = '/api/test/slow'""", Long.class,
				hour)).isEqualTo(3000L);

		// 진짜 요청도 셈 (지금 시간 · 아직 메모리) — 주소 모양으로 묶임
		mvc.perform(get("/api/postings/" + UUID.randomUUID())).andExpect(status().isNotFound());
		mvc.perform(get("/api/postings/" + UUID.randomUUID())).andExpect(status().isNotFound());

		// 바깥 사용량: Lightsail 한도 1000 중 이번 달 900 → 경고, R2 는 실패 기록만 → 실패 경고
		usage.saveOk(UsageFetcher.LIGHTSAIL, "{\"instance\":\"lftall-api\",\"quotaBytes\":1000}");
		usage.saveTransfer(LocalDate.now(ZoneOffset.UTC), 400, 500);
		usage.saveError(UsageFetcher.R2, "Cloudflare: 권한 없음");

		// AI 번역 (#203): 테스트엔 키가 없어 OFF. 이번 달 사용량 · 줄 (1개는 다시 시도 중) · 번역본 수
		jdbc.update("""
				INSERT INTO translation_usage (month, input_tokens, output_tokens, cost_micros, chars)
				VALUES (date_trunc('month', now() AT TIME ZONE 'UTC')::date, 1000, 200, 1234, 300)""");
		jdbc.update("INSERT INTO translation_queue (target_type, target_id) VALUES ('PLAYER', ?)", UUID.randomUUID());
		jdbc.update("INSERT INTO translation_queue (target_type, target_id, attempts) VALUES ('POSTING', ?, 2)",
				UUID.randomUUID());
		jdbc.update("INSERT INTO content_translations (target_type, target_id, lang, model) VALUES ('PLAYER', ?, 'en', 'm')",
				UUID.randomUUID());

		Cookie admin = admin("status-admin@lftall.gg");
		String body = mvc.perform(get("/api/admin/server-status?days=1").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.db.tables.length()").value(10))
				.andExpect(jsonPath("$.traffic.days").value(1))
				.andExpect(jsonPath("$.traffic.hours.length()").value(24))
				.andExpect(jsonPath("$.traffic.slowRoutes[0].route").value("/api/test/slow"))
				.andExpect(jsonPath("$.traffic.slowRoutes[0].requests").value(7))
				.andExpect(jsonPath("$.traffic.slowRoutes[0].avgMs").value((6 * 900 + 3000) / 7))
				.andExpect(jsonPath("$.traffic.slowRoutes[0].maxMs").value(3000))
				.andExpect(jsonPath("$.traffic.slowRoutes[0].serverErrors").value(1))
				.andExpect(jsonPath("$.lightsail.status").value("OK"))
				.andExpect(jsonPath("$.lightsail.quotaBytes").value(1000))
				.andExpect(jsonPath("$.lightsail.monthInBytes").value(400))
				.andExpect(jsonPath("$.lightsail.monthOutBytes").value(500))
				.andExpect(jsonPath("$.r2.status").value("ERROR"))
				.andExpect(jsonPath("$.r2.error").value("Cloudflare: 권한 없음"))
				.andExpect(jsonPath("$.r2.storageBytes").isEmpty())
				.andExpect(jsonPath("$.r2.freeClassA").value(1_000_000))
				.andExpect(jsonPath("$.translate.status").value("OFF"))
				.andExpect(jsonPath("$.translate.month").value(java.time.YearMonth.now(ZoneOffset.UTC).toString()))
				.andExpect(jsonPath("$.translate.costMicros").value(1234))
				.andExpect(jsonPath("$.translate.capMicros").value(5_000_000))
				.andExpect(jsonPath("$.translate.inputTokens").value(1000))
				.andExpect(jsonPath("$.translate.queued").value(2))
				.andExpect(jsonPath("$.translate.retrying").value(1))
				.andExpect(jsonPath("$.translate.translated.PLAYER").value(1))
				.andExpect(jsonPath("$.translate.translated.POSTING").value(0))
				.andExpect(jsonPath("$.translate.lastTranslatedAt").isNotEmpty())
				.andExpect(jsonPath("$.translate.cappedAt").isEmpty())
				.andExpect(jsonPath("$.translate.model").isNotEmpty())
				.andExpect(jsonPath("$.warnings", Matchers.hasItems("LIGHTSAIL_TRANSFER_HIGH", "USAGE_FETCH_FAILED")))
				.andExpect(jsonPath("$.warnings", Matchers.not(Matchers.hasItem("TRANSLATE_CAPPED"))))
				.andReturn().getResponse().getContentAsString();

		// 크기 · 한도는 0 보다 큼
		assertThat(((Number) JsonPath.read(body, "$.server.jvm.heapMax")).longValue()).as("$.server.jvm.heapMax").isPositive();
		assertThat(((Number) JsonPath.read(body, "$.server.disk.totalBytes")).longValue()).as("$.server.disk.totalBytes").isPositive();
		assertThat(((Number) JsonPath.read(body, "$.db.sizeBytes")).longValue()).as("$.db.sizeBytes").isPositive();
		assertThat(((Number) JsonPath.read(body, "$.db.connections.max")).longValue()).as("$.db.connections.max").isPositive();
		assertThat(((Number) JsonPath.read(body, "$.db.pool.max")).longValue()).as("$.db.pool.max").isPositive();

		// 지금 시간 (메모리) 의 진짜 요청: GET /api/postings/{id} 404 두 번
		List<Integer> posting = JsonPath.read(body,
				"$.traffic.busyRoutes[?(@.route=='/api/postings/{id}')].requests");
		assertThat(posting).containsExactly(2);
		int total = JsonPath.read(body, "$.traffic.total.requests");
		assertThat(total).isGreaterThanOrEqualTo(10);

		// 예약 작업: 클래스.메서드 + ShedLock 이름, 다음 실행 시각
		List<String> lock = JsonPath.read(body, "$.jobs[?(@.id=='BoardJob.run')].lock");
		assertThat(lock).containsExactly("board");
		List<String> next = JsonPath.read(body, "$.jobs[?(@.id=='TrafficJob.purge')].nextAt");
		assertThat(next).hasSize(1).doesNotContainNull();

		// 키가 없으면 NOT_CONFIGURED
		jdbc.update("DELETE FROM external_usage");
		mvc.perform(get("/api/admin/server-status").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.traffic.days").value(7))
				.andExpect(jsonPath("$.traffic.hours.length()").value(168))
				.andExpect(jsonPath("$.lightsail.status").value("NOT_CONFIGURED"))
				.andExpect(jsonPath("$.r2.status").value("NOT_CONFIGURED"))
				.andExpect(jsonPath("$.r2.buckets.length()").value(0));

		// 30일 지난 기록 삭제
		Timestamp old = Timestamp.from(Instant.now().minus(31, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS));
		jdbc.update("INSERT INTO traffic_hourly (hour_at, requests) VALUES (?, 5)", old);
		jdbc.update("INSERT INTO traffic_route_hourly (hour_at, method, route, requests) VALUES (?, 'GET', '/x', 5)", old);
		trafficJob.purge();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM traffic_hourly WHERE hour_at = ?", Integer.class, old))
				.isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM traffic_route_hourly WHERE hour_at = ?", Integer.class, old))
				.isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM traffic_hourly WHERE hour_at = ?", Integer.class, hour))
				.isOne();

		// 실패: 비로그인 404
		mvc.perform(get("/api/admin/server-status")).andExpect(status().isNotFound());
	}

	private Cookie admin(String email) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', '상태') RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"));
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, '상태', ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, email, totp.encrypt(secret));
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
