package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.Year;
import java.time.ZoneOffset;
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
import com.lftall.upload.FileStorage;

import jakarta.servlet.http.Cookie;

// #126 통합 테스트: 선수 대신 등록 — 비관리자 404 · 만들기 (14세 확인 · 허락 메모 필수, 14세 미만 400, 회원 닉네임 409,
// 사진은 그 관리자가 올린 파일) → 선수 찾기 목록 · 상세 managed (연락처는 로그인한 사람에게만, 허락 메모는 안 나감) →
// 본인이 같은 닉네임으로 가입 가능 → 고치기 → 넘겨주기 (없음 404 · 구단 409 · 이미 저장 409 → 같은 playerId 가 그 회원 것) →
// 신고는 숨김만 → 완전 삭제 · 처리 기록
// #138: 이미 저장한 회원에게 overwrite 로 덮어쓰기 (없이 409 · 숨김 프로필 409 PROFILE_HIDDEN · 옛 주소 404)
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=managed-player")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ManagedPlayerFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	FileStorage storage;

	@Test
	void 대신_등록하고_넘겨주기() throws Exception {
		Cookie admin = admin("mpl-op@lftall.gg", "민지");
		Cookie viewer = signupPlayer("mpl-viewer@lftall.gg", "MplViewer");
		signupOrg("mpl-org@lftall.gg", "Mpl Club");

		// 비관리자 404
		mvc.perform(get("/api/admin/managed-players").cookie(viewer)).andExpect(status().isNotFound());
		create(viewer, form("ProxyAce", "")).andExpect(status().isNotFound());

		// 14세 확인 · 허락 메모 필수, 14세 미만이 분명하면 400, 회원이 쓰는 닉네임 409
		create(admin, form("ProxyAce", "").replace("\"ageConfirmed\":true", "\"ageConfirmed\":false"))
				.andExpect(status().isBadRequest());
		create(admin, form("ProxyAce", "").replace("디스코드 DM 2026-10-29 허락", ""))
				.andExpect(status().isBadRequest());
		int young = Year.now(ZoneOffset.UTC).getValue() - 13;
		create(admin, form("ProxyAce", ",\"birthYear\":" + young)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("UNDER_14"));
		create(admin, form("MplViewer", "")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NICKNAME_TAKEN"));
		// 사진: 다른 사람이 올린 파일은 400, 그 관리자가 올린 파일은 됨
		String othersAvatar = upload("mpl-viewer@lftall.gg");
		create(admin, form("ProxyAce", ",\"avatarUrl\":\"" + othersAvatar + "\"")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		String avatar = upload("mpl-op@lftall.gg");
		String id = JsonPath.read(create(admin, form("ProxyAce", ",\"avatarUrl\":\"" + avatar + "\""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.player.nickname").value("ProxyAce"))
				.andExpect(jsonPath("$.player.managed").value(true))
				.andExpect(jsonPath("$.player.contact").value("ace#0001"))
				.andExpect(jsonPath("$.player.avatarUrl").value(avatar))
				.andExpect(jsonPath("$.player.isNew").doesNotExist())
				.andExpect(jsonPath("$.permissionNote").value("디스코드 DM 2026-10-29 허락"))
				.andReturn().getResponse().getContentAsString(), "$.player.playerId");

		// 관리자 목록
		mvc.perform(get("/api/admin/managed-players").cookie(admin)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].player.playerId").value(id))
				.andExpect(jsonPath("$[0].permissionNote").value("디스코드 DM 2026-10-29 허락"));

		// 선수 찾기 목록 · 상세: managed, 연락처는 로그인한 사람에게만, 허락 메모는 안 나감
		mvc.perform(get("/api/players")).andExpect(status().isOk())
				.andExpect(jsonPath("$[?(@.playerId == '" + id + "')].managed").value(hasItem(true)));
		mvc.perform(get("/api/players/" + id)).andExpect(status().isOk())
				.andExpect(jsonPath("$.managed").value(true))
				.andExpect(jsonPath("$.contact").doesNotExist())
				.andExpect(jsonPath("$.discord").doesNotExist())
				.andExpect(jsonPath("$.permissionNote").doesNotExist());
		mvc.perform(get("/api/players/" + id).cookie(viewer)).andExpect(status().isOk())
				.andExpect(jsonPath("$.contact").value("ace#0001"));

		// 본인이 같은 닉네임으로 가입 가능 (대신 등록한 프로필은 닉네임을 차지하지 않음)
		Cookie ace = signupPlayer("mpl-ace@lftall.gg", "ProxyAce");

		// 고치기: 보낸 키만, 허락 메모는 못 지움
		edit(admin, id, "{\"permissionNote\":\"\"}").andExpect(status().isBadRequest());
		edit(admin, id, "{\"bio\":\"Main tank\",\"contact\":\"ace#0002\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.player.bio").value("Main tank"))
				.andExpect(jsonPath("$.player.contact").value("ace#0002"))
				.andExpect(jsonPath("$.player.currentTier").value("다이아 1"))
				.andExpect(jsonPath("$.permissionNote").value("디스코드 DM 2026-10-29 허락"));

		// 넘겨주기: 없는 이메일 404 · 구단 계정 409 · 이미 프로필을 저장한 선수 409
		handover(admin, id, "nobody@lftall.gg").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
		handover(admin, id, "mpl-org@lftall.gg").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_PLAYER_ACCOUNT"));
		mvc.perform(patch("/api/players/me").cookie(viewer).contentType(MediaType.APPLICATION_JSON)
				.content("{\"bio\":\"saved\"}")).andExpect(status().isOk());
		handover(admin, id, "mpl-viewer@lftall.gg").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PROFILE_ALREADY_SAVED"));

		// 아직 저장 안 한 선수 → 같은 playerId 가 그 회원 것 (가입 때 생긴 빈 프로필은 지움)
		handover(admin, id, "mpl-ace@lftall.gg").andExpect(status().isOk())
				.andExpect(jsonPath("$.playerId").value(id));
		mvc.perform(get("/api/players/me").cookie(ace)).andExpect(status().isOk())
				.andExpect(jsonPath("$.playerId").value(id))
				.andExpect(jsonPath("$.nickname").value("ProxyAce"))
				.andExpect(jsonPath("$.bio").value("Main tank"))
				.andExpect(jsonPath("$.managed").doesNotExist())
				.andExpect(jsonPath("$.contact").doesNotExist())
				.andExpect(jsonPath("$.isNew").doesNotExist());
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM player_profiles p JOIN users u ON u.id = p.user_id WHERE u.email = 'mpl-ace@lftall.gg'""",
				Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT permission_note FROM player_profiles WHERE id = ?::uuid", String.class, id))
				.isNull();
		mvc.perform(get("/api/admin/managed-players/" + id).cookie(admin)).andExpect(status().isNotFound());
		// 넘겨받은 뒤엔 본인이 고침
		mvc.perform(patch("/api/players/me").cookie(ace).contentType(MediaType.APPLICATION_JSON)
				.content("{\"bio\":\"Mine now\"}")).andExpect(status().isOk());

		List<String> actions = jdbc.queryForList(
				"SELECT action FROM audit_log WHERE target_id = ? AND link = 'managed' ORDER BY at", String.class, id);
		assertThat(actions).containsExactly("대신 등록", "대신 등록한 선수 수정", "넘겨주기");
	}

	@Test
	void 신고는_숨김만_그리고_완전_삭제() throws Exception {
		Cookie admin = admin("mpl-op2@lftall.gg", "준호");
		Cookie reporter = signupPlayer("mpl-rep@lftall.gg", "MplReporter");
		String id = JsonPath.read(create(admin, form("ProxyBee", "")).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.player.playerId");

		// 신고: 경고 · 정지는 제재할 회원이 없어서 409, 숨김은 됨 → 상세 404 · 목록에서 빠짐
		mvc.perform(post("/api/reports").cookie(reporter).contentType(MediaType.APPLICATION_JSON).content("""
				{"kind":"프로필","targetId":"%s","reason":"사칭 의심","text":""}""".formatted(id)))
				.andExpect(status().isNoContent());
		UUID caseId = jdbc.queryForObject("SELECT id FROM report_cases WHERE target_id = ?::uuid AND status = 'OPEN'",
				UUID.class, id);
		mvc.perform(get("/api/admin/reports").cookie(admin)).andExpect(status().isOk());
		mvc.perform(post("/api/admin/reports/" + caseId + "/resolve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"WARN\",\"ownerMessage\":\"경고\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_MEMBER_TO_SANCTION"));
		mvc.perform(post("/api/admin/reports/" + caseId + "/resolve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"HIDE\",\"ownerMessage\":\"숨김\"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/players/" + id)).andExpect(status().isNotFound());
		mvc.perform(get("/api/players")).andExpect(jsonPath("$[?(@.playerId == '" + id + "')]").isEmpty());

		// 본인 요청 → 완전 삭제 (복구 없음), 두 번째는 404
		mvc.perform(delete("/api/admin/managed-players/" + id).cookie(reporter)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/admin/managed-players/" + id).cookie(admin)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/admin/managed-players/" + id).cookie(admin)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM player_profiles WHERE id = ?::uuid", Integer.class, id))
				.isZero();
		assertThat(jdbc.queryForObject(
				"SELECT category FROM audit_log WHERE target_id = ? AND action = '대신 등록한 선수 삭제'", String.class, id))
				.isEqualTo("IRREVERSIBLE");
	}

	@Test
	void 이미_저장한_회원에게_덮어쓰기_넘겨주기() throws Exception {
		Cookie admin = admin("mpl-op3@lftall.gg", "서연");
		String id = JsonPath.read(create(admin, form("ProxyCat", "")).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.player.playerId");

		// 본인이 같은 닉네임으로 가입 · 저장 → overwrite 없이는 409
		Cookie cat = signupPlayer("mpl-cat@lftall.gg", "ProxyCat");
		String oldId = JsonPath.read(mvc.perform(patch("/api/players/me").cookie(cat)
				.contentType(MediaType.APPLICATION_JSON).content("{\"bio\":\"my own\"}")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.playerId");
		handover(admin, id, "mpl-cat@lftall.gg").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PROFILE_ALREADY_SAVED"));

		// 신고로 숨겨진 프로필은 덮어쓰기 불가
		jdbc.update("UPDATE player_profiles SET hidden_at = now() WHERE id = ?::uuid", oldId);
		handover(admin, id, "mpl-cat@lftall.gg", true).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PROFILE_HIDDEN"));
		jdbc.update("UPDATE player_profiles SET hidden_at = NULL WHERE id = ?::uuid", oldId);

		// overwrite → 회원 프로필이 대신 등록한 것으로 바뀜, 옛 주소 404
		handover(admin, id, "mpl-cat@lftall.gg", true).andExpect(status().isOk())
				.andExpect(jsonPath("$.playerId").value(id));
		mvc.perform(get("/api/players/me").cookie(cat)).andExpect(status().isOk())
				.andExpect(jsonPath("$.playerId").value(id))
				.andExpect(jsonPath("$.nickname").value("ProxyCat"))
				.andExpect(jsonPath("$.currentTier").value("다이아 1"))
				.andExpect(jsonPath("$.managed").doesNotExist());
		mvc.perform(get("/api/players/" + oldId)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM player_profiles p JOIN users u ON u.id = p.user_id WHERE u.email = 'mpl-cat@lftall.gg'""",
				Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				SELECT category FROM audit_log WHERE target_id = ? AND action = '넘겨주기 (기존 프로필 덮어씀)'""",
				String.class, id)).isEqualTo("IRREVERSIBLE");
	}

	/** 만들기 요청 — extra 는 ",\"키\":값" 모양으로 덧붙임 */
	private static String form(String nickname, String extra) {
		return """
				{"nickname":"%s","gameTitle":"OW2","region":"KR","level":"AMATEUR","roles":["PLAYER"],
				 "position":"탱커","currentTier":"다이아 1","contact":"ace#0001",
				 "permissionNote":"디스코드 DM 2026-10-29 허락","ageConfirmed":true%s}""".formatted(nickname, extra);
	}

	private ResultActions create(Cookie who, String body) throws Exception {
		return mvc.perform(post("/api/admin/managed-players").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions edit(Cookie who, String id, String body) throws Exception {
		return mvc.perform(patch("/api/admin/managed-players/" + id).cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions handover(Cookie who, String id, String email) throws Exception {
		return handover(who, id, email, false);
	}

	private ResultActions handover(Cookie who, String id, String email, boolean overwrite) throws Exception {
		return mvc.perform(post("/api/admin/managed-players/" + id + "/handover").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email
						+ "\",\"memo\":\"디스코드 요청\",\"overwrite\":" + overwrite + "}"));
	}

	/** 그 회원이 올린 공개 AVATAR 파일 (기록만) → 주소 */
	private String upload(String email) {
		String key = "avatar/" + UUID.randomUUID() + ".png";
		jdbc.update("""
				INSERT INTO uploads (owner_user_id, purpose, storage_key, content_type, size_bytes)
				SELECT id, 'AVATAR', ?, 'image/png', 100 FROM users WHERE email = ?""", key, email);
		return storage.publicUrl(key);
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

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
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
