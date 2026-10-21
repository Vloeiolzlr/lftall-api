package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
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
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

// 2단계-3 통합 테스트: 가입하면 프로필 생김 → 내 프로필 수정 → 보는 사람별 연락처 → 남의 것 · 남의 사진 거절
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PlayerFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 내_프로필_수정과_연락처_공개() throws Exception {
		Cookie me = signup("player-me@lftall.gg", "Haewol", "오버워치 2");
		Cookie other = signup("player-other@lftall.gg", "Sora", null);

		// 가입하면 프로필이 생김 — 대표 게임은 표시값, 아직 저장 전이라 isNew
		String body = mvc.perform(get("/api/players/me").cookie(me))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.nickname").value("Haewol"))
				.andExpect(jsonPath("$.gameTitle").value("오버워치 2"))
				.andExpect(jsonPath("$.roles[0]").value("PLAYER"))
				.andExpect(jsonPath("$.openToOffers").value(true))
				.andExpect(jsonPath("$.isNew").value(true))
				.andReturn().getResponse().getContentAsString();
		String id = JsonPath.read(body, "$.playerId");
		String avatar = upload(me, "AVATAR");

		// 수정 → PlayerProfile (지역은 표시값으로 받고 표시값으로 돌려줌)
		String saved = mvc.perform(patch("/api/players/" + id).cookie(me).contentType(MediaType.APPLICATION_JSON).content("""
				{"position":"탱커","currentTier":"그랜드마스터","tierDivision":"4","level":"PRO","region":"한국",
				 "teamHistory":[{"teamName":"Overclock Seoul","period":"2025.03 - now","current":true}],
				 "avatarUrl":"%s","views":999,"playerId":"x"}""".formatted(avatar)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.playerId").value(id))
				.andExpect(jsonPath("$.region").value("한국"))
				.andExpect(jsonPath("$.level").value("PRO"))
				.andExpect(jsonPath("$.avatarUrl").value(avatar))
				.andExpect(jsonPath("$.teamHistory[0].current").value(true))
				.andExpect(jsonPath("$.views").value(0))
				.andExpect(jsonPath("$.isNew").doesNotExist())
				.andReturn().getResponse().getContentAsString();
		assertThat(jdbc.queryForObject("SELECT listed FROM player_profiles WHERE id = ?::uuid", Boolean.class, id))
				.isTrue();

		// 디스코드 연결한 셈 치고 → 비로그인: 연락처 없음 · 로그인: 보임 · 영입 제안 끄면 남에겐 숨김, 본인은 보임
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT user_id, 'DISCORD', 'd-1', 'haewol#2041' FROM player_profiles WHERE id = ?::uuid""", id);
		mvc.perform(get("/api/players/" + id))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.discord").doesNotExist())
				.andExpect(jsonPath("$.views").value(1));
		mvc.perform(get("/api/players/" + id).cookie(other))
				.andExpect(jsonPath("$.discord").value("haewol#2041"));
		mvc.perform(patch("/api/players/" + id + "/offers").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"openToOffers\":false}"))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/players/" + id).cookie(other))
				.andExpect(jsonPath("$.openToOffers").value(false))
				.andExpect(jsonPath("$.discord").doesNotExist());
		mvc.perform(get("/api/players/me").cookie(me))
				.andExpect(jsonPath("$.discord").value("haewol#2041"))
				.andExpect(jsonPath("$.views").value(3)); // 남이 3번 · 본인 조회는 안 셈
		// 조회수만 오른 건 "최근 수정"을 안 바꿈 (영입 제안 on/off 는 바꿈)
		jdbc.update("UPDATE player_profiles SET views = views + 1 WHERE id = ?::uuid", id);
		String before = jdbc.queryForObject("SELECT updated_at::text FROM player_profiles WHERE id = ?::uuid", String.class, id);
		jdbc.update("UPDATE player_profiles SET views = views + 1 WHERE id = ?::uuid", id);
		assertThat(jdbc.queryForObject("SELECT updated_at::text FROM player_profiles WHERE id = ?::uuid", String.class, id))
				.isEqualTo(before);
		assertThat((String) JsonPath.read(saved, "$.updatedAt")).isNotBlank();
	}

	@Test
	void 남의_프로필_남의_사진_겹치는_닉네임은_거절() throws Exception {
		Cookie me = signup("player-a@lftall.gg", "Alpha", null);
		Cookie other = signup("player-b@lftall.gg", "Bravo", null);
		String id = playerId(me);

		// 남의 프로필 수정 → 403 · 비로그인 → 401
		mvc.perform(patch("/api/players/" + id).cookie(other).contentType(MediaType.APPLICATION_JSON)
				.content("{\"bio\":\"hi\"}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_PROFILE_OWNER"));
		mvc.perform(patch("/api/players/" + id).contentType(MediaType.APPLICATION_JSON).content("{\"bio\":\"hi\"}"))
				.andExpect(status().isUnauthorized());

		// 남이 올린 사진 · 용도가 다른 내 사진 → 400 INVALID_UPLOAD
		for (String url : new String[] { upload(other, "AVATAR"), upload(me, "HIGHLIGHT"), "https://evil.test/a.png" }) {
			mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
					.content("{\"avatarUrl\":\"" + url + "\"}"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		}

		// 닉네임: 가입 · 수정 모두 대소문자 무시하고 겹치면 409
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signupJson(
				"player-c@lftall.gg", "ALPHA", null)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NICKNAME_TAKEN"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = 'player-c@lftall.gg'", Integer.class))
				.isZero();
		mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"nickname\":\"bravo\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NICKNAME_TAKEN"));

		// 정해진 값이 아닌 지역 → 400
		mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"region\":\"MARS\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

		// 신고로 숨긴 프로필 → 남에겐 404, 본인은 보임 · 없는 id → 404
		jdbc.update("UPDATE player_profiles SET hidden_at = now() WHERE id = ?::uuid", id);
		mvc.perform(get("/api/players/" + id).cookie(other)).andExpect(status().isNotFound());
		mvc.perform(get("/api/players/" + id).cookie(me)).andExpect(status().isOk());
		mvc.perform(get("/api/players/" + UUID.randomUUID())).andExpect(status().isNotFound());
		mvc.perform(get("/api/players/me")).andExpect(status().isUnauthorized());
	}

	@Test
	void 구단_가입은_구단_이름과_게임을_저장() throws Exception {
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"org-signup@lftall.gg","password":"Passw0rd!23","role":"ORG","orgName":"Overclock Seoul",
				 "gameTitles":["오버워치 2","VAL"],"agreedToTerms":true}"""))
				.andExpect(status().isCreated());
		var row = jdbc.queryForMap("""
				SELECT o.name, array_to_string(o.games, ',') AS games FROM orgs o JOIN users u ON u.id = o.owner_user_id
				WHERE u.email = 'org-signup@lftall.gg'""");
		assertThat(row).containsEntry("name", "Overclock Seoul").containsEntry("games", "OW2,VAL");
	}

	@Test
	void 선수_찾기_목록은_채운_프로필만_역할별로() throws Exception {
		Cookie both = signup("list-both@lftall.gg", "ListBoth", "발로란트");
		Cookie off = signup("list-off@lftall.gg", "ListOff", "발로란트");
		signup("list-empty@lftall.gg", "ListEmpty", "발로란트"); // 필수 항목 안 채움 → 안 나옴
		String bothId = playerId(both);
		String offId = playerId(off);
		String avatar = upload(both, "AVATAR");

		// 선수 + 스태프 둘 다 → 두 줄
		mvc.perform(patch("/api/players/me").cookie(both).contentType(MediaType.APPLICATION_JSON).content("""
				{"roles":["PLAYER","STAFF"],"position":"타격대","currentTier":"불멸","level":"PRO","region":"KR",
				 "career":"2년","picks":"제트","staffPosition":"코치","staffCareer":"3년 이상","staffNote":"신인 육성",
				 "avatarUrl":"%s"}""".formatted(avatar)))
				.andExpect(status().isOk());
		// 채웠지만 영입 제안 끔 → 안 나옴
		mvc.perform(patch("/api/players/me").cookie(off).contentType(MediaType.APPLICATION_JSON).content("""
				{"position":"감시자","currentTier":"초월자","level":"AMATEUR","region":"한국","openToOffers":false}"""))
				.andExpect(status().isOk());
		// 사진 없이 채움 → 나오지만 avatarUrl 없음
		mvc.perform(patch("/api/players/me").cookie(signup("list-nophoto@lftall.gg", "ListNoPhoto", "발로란트"))
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"position":"감시자","currentTier":"초월자","level":"AMATEUR","region":"한국"}"""))
				.andExpect(status().isOk());

		String list = mvc.perform(get("/api/players"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		java.util.List<java.util.Map<String, Object>> mine = JsonPath.read(list, "$[?(@.playerId == '" + bothId + "')]");
		assertThat(mine).hasSize(2);
		assertThat(mine.get(0)).containsEntry("kind", "PLAYER").containsEntry("gameTitle", "발로란트")
				.containsEntry("position", "타격대").containsEntry("tier", "불멸").containsEntry("region", "한국")
				.containsEntry("career", "2년").containsEntry("picks", "제트").containsEntry("openToOffers", true)
				.containsEntry("avatarUrl", avatar);
		assertThat(mine.get(1)).containsEntry("kind", "STAFF").containsEntry("position", "코치")
				.containsEntry("tier", "3년 이상").containsEntry("career", "3년 이상").containsEntry("picks", "신인 육성")
				.containsEntry("avatarUrl", avatar);
		// 사진이 없으면 avatarUrl 칸이 빠짐
		java.util.List<java.util.Map<String, Object>> noPhoto = JsonPath.read(list,
				"$[?(@.nickname == 'ListNoPhoto')]");
		assertThat(noPhoto).hasSize(1);
		assertThat(noPhoto.get(0)).doesNotContainKey("avatarUrl");
		assertThat(list).doesNotContain(offId).doesNotContain("ListEmpty");

		// 신고로 숨기면 빠짐
		jdbc.update("UPDATE player_profiles SET hidden_at = now() WHERE id = ?::uuid", bothId);
		assertThat(mvc.perform(get("/api/players")).andReturn().getResponse().getContentAsString())
				.doesNotContain(bothId);
	}

	// ─────────── 도우미 ───────────

	private Cookie signup(String email, String nickname, String game) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(signupJson(email, nickname, game)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private static String signupJson(String email, String nickname, String game) {
		return """
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s",%s"agreedToTerms":true}
				""".formatted(email, nickname, game == null ? "" : "\"mainGameTitle\":\"" + game + "\",");
	}

	private String playerId(Cookie me) throws Exception {
		return JsonPath.read(mvc.perform(get("/api/players/me").cookie(me)).andReturn().getResponse()
				.getContentAsString(), "$.playerId");
	}

	private String upload(Cookie who, String purpose) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "a.png", "image/png", out.toByteArray()))
				.param("purpose", purpose).cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

}
