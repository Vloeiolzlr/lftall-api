package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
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
import com.lftall.character.CharacterSyncJob;

import jakarta.servlet.http.Cookie;

// #163 주요 요원 · 영웅 · 챔피언 — 목록 자동 갱신 · 관리자 추가 · 삭제 · 프로필 저장 · 예전 글 옮기기 (가짜 목록: TestcontainersConfiguration)
@SpringBootTest(properties = "lftall.test.db=characters")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CharacterFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	CharacterSyncJob sync;

	@BeforeEach
	void 목록_받기() {
		sync.sync();
	}

	@Test
	void 자동_갱신_관리자_추가_삭제() throws Exception {
		mvc.perform(get("/api/characters?game=오버워치 2")).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].id").value("dva")) // 영문 · 숫자가 먼저, 그다음 가나다
				.andExpect(jsonPath("$[?(@.id == 'kiriko')].name").value("키리코"))
				.andExpect(jsonPath("$[?(@.id == 'kiriko')].nameEn").value("Kiriko"));
		mvc.perform(get("/api/characters?game=VAL")).andExpect(jsonPath("$.length()").value(2));
		mvc.perform(get("/api/characters?game=롤")).andExpect(status().isBadRequest());

		// 관리자가 아니면 404
		Cookie player = signup("char-p0@lftall.gg", "CharP0");
		mvc.perform(get("/api/admin/characters?game=OW2").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/admin/characters/OW2/ana").cookie(player)).andExpect(status().isNotFound());

		Cookie admin = admin("char-admin@lftall.gg");
		// 지우면 공개 목록에서 빠지고, 자동 갱신이 다시 돌아도 안 돌아옴. 관리자 목록엔 deleted: true
		mvc.perform(delete("/api/admin/characters/OW2/ana").cookie(admin)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/admin/characters/OW2/ana").cookie(admin)).andExpect(status().isNotFound());
		sync.sync();
		mvc.perform(get("/api/characters?game=OW2")).andExpect(jsonPath("$[?(@.id == 'ana')]").isEmpty());
		mvc.perform(get("/api/admin/characters?game=OW2").cookie(admin))
				.andExpect(jsonPath("$[?(@.id == 'ana')].deleted").value(true));

		// 다시 추가하면 되살아남 (id 는 영어 이름으로)
		mvc.perform(post("/api/admin/characters").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"OW2\",\"name\":\"아나\",\"nameEn\":\"Ana\"}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.id").value("ana"));
		mvc.perform(get("/api/characters?game=OW2")).andExpect(jsonPath("$[?(@.id == 'ana')].name").value("아나"));

		// 새 영웅 · 같은 이름은 409 · 이름 빠지면 400
		mvc.perform(post("/api/admin/characters").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"오버워치 2\",\"name\":\"제트팩 캣\",\"nameEn\":\"Jetpack Cat\"}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.id").value("jetpack-cat"));
		mvc.perform(post("/api/admin/characters").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"OW2\",\"name\":\"키리코\",\"nameEn\":\"Kiriko 2\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHARACTER_EXISTS"));
		mvc.perform(post("/api/admin/characters").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"OW2\",\"nameEn\":\"Nobody\"}"))
				.andExpect(status().isBadRequest());

		assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE target_type = 'character' ORDER BY at",
				String.class)).containsExactly("캐릭터 삭제", "캐릭터 추가", "캐릭터 추가");
	}

	@Test
	void 프로필에_최대_3개_저장() throws Exception {
		Cookie player = signup("char-p1@lftall.gg", "CharP1");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gameTitle\":\"오버워치 2\",\"characters\":[\"kiriko\",\"dva\",\"kiriko\"]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.characters.length()").value(2))
				.andExpect(jsonPath("$.characters[0].id").value("kiriko"))
				.andExpect(jsonPath("$.characters[1].nameEn").value("D.Va"))
				.andExpect(jsonPath("$.picks").value("키리코 · D.Va"));

		// 4개 · 다른 게임 캐릭터 · 모르는 id 는 400 (저장 안 됨)
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"characters\":[\"kiriko\",\"dva\",\"ana\",\"soldier-76\"]}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"characters\":[\"jett\"]}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CHARACTER"));
		mvc.perform(get("/api/players/me").cookie(player)).andExpect(jsonPath("$.characters.length()").value(2));

		// 관리자가 지운 캐릭터는 계속 보이다가, 다음 저장 때 빠짐
		jdbc.update("UPDATE game_characters SET deleted_at = now() WHERE game = 'OW2' AND slug = 'dva'");
		mvc.perform(get("/api/players/me").cookie(player)).andExpect(jsonPath("$.characters.length()").value(2));
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"realName\":\"홍길동\"}"))
				.andExpect(jsonPath("$.characters.length()").value(1));
		jdbc.update("UPDATE game_characters SET deleted_at = NULL WHERE game = 'OW2' AND slug = 'dva'");

		// 게임을 바꾸면 비움
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gameTitle\":\"발로란트\"}"))
				.andExpect(jsonPath("$.characters").isEmpty())
				.andExpect(jsonPath("$.picks").doesNotExist());
	}

	@Test
	void 예전_글은_맞춘_것만_옮기고_수정_시각은_그대로() throws Exception {
		Cookie player = signup("char-p2@lftall.gg", "CharP2");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gameTitle\":\"OW2\",\"picks\":\"키리코,솔저:76 . d.va 디바\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.picks").value("키리코,솔저:76 . d.va 디바")) // 아직 안 옮김 → 예전 글 그대로
				.andExpect(jsonPath("$.characters").isEmpty());
		UUID id = jdbc.queryForObject("SELECT id FROM player_profiles WHERE nickname = 'CharP2'", UUID.class);
		Instant updated = jdbc.queryForObject("SELECT updated_at FROM player_profiles WHERE id = ?", Instant.class, id);

		sync.sync();

		assertThat(List.of((String[]) jdbc.queryForObject("SELECT characters FROM player_profiles WHERE id = ?",
				java.sql.Array.class, id).getArray())).containsExactly("kiriko", "soldier-76", "dva");
		assertThat(jdbc.queryForObject("SELECT updated_at FROM player_profiles WHERE id = ?", Instant.class, id))
				.isEqualTo(updated);
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.picks").value("키리코 · 솔저: 76 · D.Va"))
				.andExpect(jsonPath("$.characters[1].id").value("soldier-76"));

		// 한 번 옮긴 프로필은 다시 안 건드림 · 선수가 직접 고치면 수정 시각이 바뀜
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"characters\":[\"ana\"]}")).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("SELECT updated_at FROM player_profiles WHERE id = ?", Instant.class, id))
				.isAfter(updated);
		sync.sync();
		mvc.perform(get("/api/players/me").cookie(player)).andExpect(jsonPath("$.characters[0].id").value("ana"));
	}

	// ─────────── 도우미 ───────────

	private Cookie signup(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie admin(String email) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', '캐릭터관리') RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"));
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, '캐릭터관리', ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, email, totp.encrypt(secret));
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
