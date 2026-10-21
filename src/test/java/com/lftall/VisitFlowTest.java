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
import com.lftall.site.VisitService;

import jakarta.servlet.http.Cookie;

// #98 통합 테스트: 방문자 세기 (같은 사람 하루 1명 · 다른 사람 · 봇 · /admin 제외) → 대시보드 series.visit, 정리 job
// 방문 수를 세므로 이 클래스만 쓰는 DB
@SpringBootTest(properties = "lftall.test.db=visits")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VisitFlowTest {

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
	VisitService visits;

	@Test
	void 방문자_세기_대시보드() throws Exception {
		// 같은 사람(IP + 브라우저) 3번 → 1명 · 3페이지
		visit("/", "59.10.1.1", CHROME).andExpect(status().isNoContent());
		visit("/players", "59.10.1.1", CHROME).andExpect(status().isNoContent());
		visit("/postings", "59.10.1.1", CHROME).andExpect(status().isNoContent());
		// 다른 IP · 같은 IP 다른 브라우저 → 2명 더
		visit("/", "59.10.1.2", CHROME).andExpect(status().isNoContent());
		visit("/", "59.10.1.1", "Mozilla/5.0 (iPhone) Safari/605.1").andExpect(status().isNoContent());
		// 봇 · 빈 브라우저 정보 · 관리자 화면 → 204 지만 안 셈. 본문 없이 와도 셈 (1명 더)
		visit("/", "66.249.1.1", "Mozilla/5.0 (compatible; Googlebot/2.1)").andExpect(status().isNoContent());
		visit("/", "59.10.1.3", null).andExpect(status().isNoContent());
		visit("/admin/members", "59.10.1.4", CHROME).andExpect(status().isNoContent());
		mvc.perform(post("/api/visits").with(r -> {
			r.setRemoteAddr("59.10.1.5");
			return r;
		}).header("User-Agent", CHROME)).andExpect(status().isNoContent());

		LocalDate today = LocalDate.now(KST);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visits WHERE day = ?", Integer.class, today)).isEqualTo(4);
		assertThat(jdbc.queryForObject("SELECT sum(views) FROM site_visits WHERE day = ?", Integer.class, today)).isEqualTo(6);
		// IP 원문은 어디에도 없음 (해시 32바이트만)
		assertThat(jdbc.queryForList("SELECT length(visitor) FROM site_visits", Integer.class)).containsOnly(32);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visit_salts", Integer.class)).isEqualTo(1);

		// 대시보드: 30일, 마지막이 오늘 4명, 사흘 전 기록도 그 날짜에
		jdbc.update("INSERT INTO site_visits (day, visitor, views) VALUES (?, '\\x01'::bytea, 2), (?, '\\x02'::bytea, 1)",
				today.minusDays(3), today.minusDays(3));
		Cookie op = admin("visit-op@lftall.gg", "민지", "OPERATOR");
		List<Integer> series = JsonPath.read(mvc.perform(get("/api/admin/dashboard").cookie(op)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.series.visit");
		assertThat(series).hasSize(30);
		assertThat(series.get(29)).isEqualTo(4);
		assertThat(series.get(26)).isEqualTo(2);
		assertThat(series.get(0)).isZero();

		// 정리: 지난 날 무작위 값 · 400일 지난 기록만 지움
		jdbc.update("INSERT INTO site_visit_salts (day, salt) VALUES (?, '\\x00'::bytea)", today.minusDays(1));
		jdbc.update("INSERT INTO site_visits (day, visitor) VALUES (?, '\\x03'::bytea)", today.minusDays(401));
		assertThat(visits.purge()).containsExactly(1, 1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visit_salts", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visits", Integer.class)).isEqualTo(6);
		// 정리 뒤에도 오늘 같은 사람은 같은 사람
		visit("/", "59.10.1.1", CHROME).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visits WHERE day = ?", Integer.class, today)).isEqualTo(4);
	}

	private ResultActions visit(String path, String ip, String userAgent) throws Exception {
		var req = post("/api/visits").contentType(MediaType.APPLICATION_JSON).content("{\"path\":\"" + path + "\"}")
				.with(r -> {
					r.setRemoteAddr(ip);
					return r;
				});
		if (userAgent != null) {
			req.header("User-Agent", userAgent);
		}
		return mvc.perform(req);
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
