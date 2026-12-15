package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;
import com.lftall.site.AdminIps;

import jakarta.servlet.http.Cookie;

// #195 통합 테스트: 관리자가 쓴 IP 를 기억 → 그 IP 의 방문 · 조회수는 안 셈, 다른 IP 는 그대로. 목록 · 삭제 · 30일 정리
// 방문 기록을 세므로 이 클래스만 쓰는 DB
@SpringBootTest(properties = "lftall.test.db=adminip")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AdminIpFlowTest {

	private static final String CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/141.0 Safari/537.36";
	private static final String ADMIN_IP = "203.0.113.7";
	private static final String GUEST_IP = "198.51.100.9";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	AdminIps adminIps;

	@Test
	void 관리자_IP_는_통계와_조회수에서_빠짐() throws Exception {
		Cookie op = admin("ip-op@lftall.gg", "민지");
		Cookie player = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"ip-player@lftall.gg","password":"Passw0rd!23","role":"PLAYER","nickname":"IpTester","agreedToTerms":true}"""))
				.andExpect(status().isCreated()).andReturn().getResponse().getCookie("lftall_session");
		String id = JsonPath.read(mvc.perform(get("/api/players/me").cookie(player)).andReturn().getResponse()
				.getContentAsString(), "$.playerId");

		// 로컬 주소(127.0.0.1)에서 쓴 관리자 요청은 기억 안 함
		mvc.perform(get("/api/admin/visits/flow").cookie(op)).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM admin_ips", Integer.class)).isZero();

		// 관리자 계정으로 로그인한 채 보면 IP 와 상관없이 안 셈 (+ 이때 IP 를 기억)
		mvc.perform(from(get("/api/players/" + id).cookie(op), ADMIN_IP)).andExpect(status().isOk());
		assertThat(views(id)).isZero();
		assertThat(jdbc.queryForObject("SELECT host(ip) FROM admin_ips", String.class)).isEqualTo(ADMIN_IP);

		// 로그아웃 상태로 같은 IP → 조회수 · 방문자 수 · 방문 흐름 모두 안 셈
		mvc.perform(from(get("/api/players/" + id), ADMIN_IP)).andExpect(status().isOk());
		visit(ADMIN_IP, "/players");
		assertThat(views(id)).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visits", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews", Integer.class)).isZero();

		// 다른 IP 는 그대로 셈
		mvc.perform(from(get("/api/players/" + id), GUEST_IP)).andExpect(status().isOk());
		visit(GUEST_IP, "/players");
		assertThat(views(id)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_visits", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM site_pageviews", Integer.class)).isEqualTo(1);

		// 목록: 관리자만 (비로그인 404)
		mvc.perform(get("/api/admin/visits/ips")).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/visits/ips").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].ip").value(ADMIN_IP))
				.andExpect(jsonPath("$[0].firstSeenAt").exists())
				.andExpect(jsonPath("$[0].lastSeenAt").exists());

		// 삭제 → 감사 기록, 그 IP 는 다시 셈. 없는 IP · 이상한 값은 404
		mvc.perform(delete("/api/admin/visits/ips?ip=" + ADMIN_IP).cookie(op)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE target_type = 'ADMIN_IP'", Integer.class))
				.isEqualTo(1);
		mvc.perform(delete("/api/admin/visits/ips?ip=" + ADMIN_IP).cookie(op)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/admin/visits/ips?ip=not-an-ip").cookie(op)).andExpect(status().isNotFound());
		mvc.perform(from(get("/api/players/" + id), ADMIN_IP)).andExpect(status().isOk());
		assertThat(views(id)).isEqualTo(2);

		// 30일 넘게 안 쓴 IP 는 빼는 대상도 아니고 정리 때 지워짐
		jdbc.update("INSERT INTO admin_ips (ip, last_seen_at) VALUES ('192.0.2.1', now() - interval '31 days')");
		assertThat(adminIps.isAdminIp("192.0.2.1")).isFalse();
		assertThat(adminIps.purge()).isEqualTo(1);
	}

	private int views(String id) {
		return jdbc.queryForObject("SELECT views FROM player_profiles WHERE id = ?::uuid", Integer.class, id);
	}

	private static MockHttpServletRequestBuilder from(MockHttpServletRequestBuilder req, String ip) {
		return req.with(r -> {
			r.setRemoteAddr(ip);
			return r;
		});
	}

	private void visit(String ip, String path) throws Exception {
		String body = "{\"path\":\"" + path + "\",\"tab\":\"" + UUID.randomUUID() + "\",\"seq\":1}";
		mvc.perform(from(post("/api/visits").contentType(MediaType.APPLICATION_JSON).content(body)
				.header("User-Agent", CHROME), ip)).andExpect(status().isNoContent());
	}

	private Cookie admin(String email, String name) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, name, email, totp.encrypt(secret));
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
