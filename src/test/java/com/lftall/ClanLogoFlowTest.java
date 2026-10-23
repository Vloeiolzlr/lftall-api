package com.lftall;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// #118 통합 테스트: 클랜 로고 — 대신 만들기(관리자가 올린 CLAN_LOGO 만, 남의 파일 400) → 프로필 · 목록 · 모집 글 목록 · 상세에 logoUrl →
// 고칠 때 안 보내면 그대로 → 일반 클랜은 클랜장만 설정 (운영진 403, ORG_LOGO 용도 400, "" = 지움) →
// 넘겨주기: 받는 클랜에 로고가 없으면 이어받음
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=clan-logo")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanLogoFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 클랜_로고() throws Exception {
		Cookie admin = admin("clan-logo-admin@lftall.gg", "민지");
		Cookie leader = signupPlayer("clan-logo-leader@lftall.gg", "LogoLead");
		Cookie staff = signupPlayer("clan-logo-staff@lftall.gg", "LogoStaff");

		// 대신 만들기 — 남이 올린 파일은 400, 관리자가 올린 CLAN_LOGO 는 OK
		String leaderLogo = upload(leader, "CLAN_LOGO");
		managedClan(admin, leaderLogo).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		String adminLogo = upload(admin, "CLAN_LOGO");
		String managedId = JsonPath.read(managedClan(admin, adminLogo).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.clanId");

		// 고칠 때 logoUrl 을 안 보내면 그대로
		mvc.perform(patch("/api/admin/managed-clans/" + managedId).cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(managedForm(null)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.logoUrl").value(adminLogo));

		// 프로필 · 목록 · 모집 글 목록 · 상세
		mvc.perform(get("/api/clans/" + managedId)).andExpect(jsonPath("$.logoUrl").value(adminLogo));
		mvc.perform(get("/api/clans").param("q", "Logo Managed")).andExpect(jsonPath("$[0].logoUrl").value(adminLogo));
		String recruitId = JsonPath.read(mvc.perform(post("/api/admin/managed-clans/" + managedId + "/recruits")
				.cookie(admin).contentType(MediaType.APPLICATION_JSON).content("""
						{"recruit":{"title":"Logo clan recruits","extraGames":[],"activities":["내전"],"conditions":["voice"],
						 "body":"Weekly scrims.","close":"ALWAYS","closesAt":null,"status":"OPEN"},
						 "sourceUrl":"https://discord.com/channels/1/2/3","permissionNote":"디코 DM 허락"}"""))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		mvc.perform(get("/api/recruits").param("q", "Logo clan recruits"))
				.andExpect(jsonPath("$[0].logoUrl").value(adminLogo));
		mvc.perform(get("/api/recruits/" + recruitId)).andExpect(jsonPath("$.logoUrl").value(adminLogo));

		// 일반 클랜 — 로고 없으면 빠짐
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"Real Logo","tag":"LOGO","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"real","discordServerId":"1129384756102938118"}"""))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role)
				SELECT ?::uuid, id, 'STAFF' FROM users WHERE email = 'clan-logo-staff@lftall.gg'""", clanId);
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.logoUrl").doesNotExist());

		// 운영진은 로고를 못 바꿈, 다른 용도 파일은 400, 클랜장은 OK
		settings(staff, clanId, upload(staff, "CLAN_LOGO")).andExpect(status().isForbidden());
		settings(leader, clanId, upload(leader, "ORG_LOGO")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		settings(leader, clanId, leaderLogo).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.logoUrl").value(leaderLogo));
		settings(leader, clanId, "").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.logoUrl").doesNotExist());

		// 넘겨주기 — 받는 클랜에 로고가 없으면 이어받음
		mvc.perform(post("/api/admin/managed-clans/" + managedId + "/handover").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"clanTag\":\"LOGO\",\"memo\":\"\"}"))
				.andExpect(status().isOk());
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.logoUrl").value(adminLogo));
	}

	private ResultActions managedClan(Cookie admin, String logoUrl) throws Exception {
		return mvc.perform(post("/api/admin/managed-clans").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content(managedForm(logoUrl)));
	}

	private static String managedForm(String logoUrl) {
		return """
				{"name":"Logo Managed","tag":"LOGO","intro":"","divisions":[{"game":"OW2","server":"KR"}],
				 "externalJoinUrl":"https://discord.gg/logo"%s}"""
				.formatted(logoUrl == null ? "" : ",\"logoUrl\":\"" + logoUrl + "\"");
	}

	private ResultActions settings(Cookie who, String clanId, String logoUrl) throws Exception {
		return mvc.perform(patch("/api/clans/" + clanId).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"logoUrl\":\"" + logoUrl + "\"}"));
	}

	private String upload(Cookie who, String purpose) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "logo.png", "application/octet-stream", out.toByteArray()))
				.param("purpose", purpose).cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	/** 2단계 인증을 등록한 관리자(OPERATOR)를 넣고 로그인 → 관리자 세션 쿠키 */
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

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
