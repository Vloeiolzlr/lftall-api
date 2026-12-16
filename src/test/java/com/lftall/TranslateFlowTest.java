package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.lftall.translate.TranslationJob;
import com.lftall.translate.TranslationService;
import com.lftall.translate.Translator;

import jakarta.servlet.http.Cookie;

// #199 통합 테스트: 번역 켠 공고만 번역 · 같은 글은 다시 번역 안 함 · 바뀐 칸만 · 선수 프로필은 자동 · 월 상한에서 멈춤
// 진짜 Claude 대신 가짜 번역기 ("EN " 을 앞에 붙임, HTML 은 첫 태그 뒤에)
@SpringBootTest(properties = "lftall.test.db=translate")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, TranslateFlowTest.Fake.class })
class TranslateFlowTest {

	/** 보낸 칸 이름 기록 */
	static final List<List<String>> CALLS = new ArrayList<>();

	@TestConfiguration
	static class Fake {

		@Bean
		@Primary
		Translator fakeTranslator() {
			return new Translator() {

				@Override
				public boolean enabled() {
					return true;
				}

				@Override
				public String model() {
					return "fake";
				}

				@Override
				public double inputPricePerMTok() {
					return 1;
				}

				@Override
				public double outputPricePerMTok() {
					return 1;
				}

				@Override
				public Result translate(Map<String, String> fields) {
					CALLS.add(new ArrayList<>(fields.keySet()));
					Map<String, String> out = new LinkedHashMap<>();
					fields.forEach((k, v) -> out.put(k, v.startsWith("<") ? v.replaceFirst(">", ">EN ") : "EN " + v));
					return new Result(out, "fake", 100, 100);
				}
			};
		}

	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TranslationService translations;

	@Autowired
	TranslationJob job;

	@Test
	void 번역_켠_공고만_바뀐_칸만_번역() throws Exception {
		CALLS.clear();
		jdbc.update("DELETE FROM translation_queue"); // 다른 테스트가 남긴 줄
		Cookie org = signupOrg("tr-org@lftall.gg", "Translate Seoul");
		String deadline = LocalDate.now().plusDays(10).toString();

		// 번역 안 켠 공고 → 줄에는 구단만, 번역본 없음
		String id = JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 영입", deadline, null))).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
		translations.runBatch();
		assertThat(CALLS).isEmpty();
		assertThat(rows("POSTING")).isZero();
		mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.translateEn").value(false));

		// 수정에서 켬 → 제목 · 블록 칸이 번역됨. HTML 은 태그 그대로
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 영입", deadline, true))).andExpect(status().isOk());
		translations.runBatch();
		assertThat(CALLS).hasSize(1);
		assertThat(CALLS.get(0)).containsExactly("title", "sections.0.heading", "sections.0.body", "sections.1.heading",
				"sections.1.items.0");
		assertThat(text("POSTING", id, "title")).isEqualTo("EN 메인탱커 영입");
		assertThat(text("POSTING", id, "sections.0.body")).isEqualTo("<p>EN 1군 로스터 메인탱커를 영입합니다.</p>");
		mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.translateEn").value(true));

		// 같은 글을 다시 저장 (translateEn 안 보냄 = 그대로 켬) → 번역기 안 부름
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 영입", deadline, null))).andExpect(status().isOk());
		translations.runBatch();
		assertThat(CALLS).hasSize(1);

		// 제목만 바꿈 → 제목 한 칸만
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 급구", deadline, null))).andExpect(status().isOk());
		translations.runBatch();
		assertThat(CALLS).hasSize(2);
		assertThat(CALLS.get(1)).containsExactly("title");
		assertThat(text("POSTING", id, "title")).isEqualTo("EN 메인탱커 급구");

		// 응답: ?lang=en 일 때만 translation 칸. 원래 칸은 그대로 (한국어)
		mvc.perform(get("/api/postings/" + id))
				.andExpect(jsonPath("$.title").value("메인탱커 급구"))
				.andExpect(jsonPath("$.translation").doesNotExist());
		mvc.perform(get("/api/postings/" + id + "?lang=en"))
				.andExpect(jsonPath("$.title").value("메인탱커 급구"))
				.andExpect(jsonPath("$.org.name").value("Translate Seoul"))
				.andExpect(jsonPath("$.translation.lang").value("en"))
				.andExpect(jsonPath("$.translation.machine").value(true))
				.andExpect(jsonPath("$.translation.fields.title").value("EN 메인탱커 급구"))
				.andExpect(jsonPath("$.translation.fields['sections.1.items.0']").value("EN OWCS 본선 경험"))
				.andExpect(jsonPath("$.translation.fields.description").value("EN 1군 로스터 메인탱커를 영입합니다."));
		mvc.perform(get("/api/postings?lang=en"))
				.andExpect(jsonPath("$.content[0].postingId").value(id))
				.andExpect(jsonPath("$.content[0].views").doesNotExist())
				.andExpect(jsonPath("$.content[0].translation.fields.title").value("EN 메인탱커 급구"))
				.andExpect(jsonPath("$.content[0].translation.fields.description").value("EN 1군 로스터 메인탱커를 영입합니다."))
				.andExpect(jsonPath("$.content[0].translation.fields['sections.0.body']").doesNotExist());
		mvc.perform(get("/api/postings")).andExpect(jsonPath("$.content[0].translation").doesNotExist());

		// 구단 소개: 번역 켠 공고가 있으니 같이 번역
		String orgId = JsonPath.read(mvc.perform(get("/api/postings/" + id)).andReturn().getResponse()
				.getContentAsString(), "$.org.orgId");
		jdbc.update("UPDATE orgs SET intro = '<p>서울 기반 오버워치 팀</p>' WHERE id = ?::uuid", orgId);
		translations.enqueue(com.lftall.translate.TranslationRepository.Target.ORG, java.util.UUID.fromString(orgId));
		translations.runBatch();
		assertThat(text("ORG", orgId, "intro")).isEqualTo("<p>EN 서울 기반 오버워치 팀</p>");
		mvc.perform(get("/api/orgs/" + orgId + "?lang=en"))
				.andExpect(jsonPath("$.name").value("Translate Seoul"))
				.andExpect(jsonPath("$.translation.fields.intro").value("<p>EN 서울 기반 오버워치 팀</p>"));
		mvc.perform(get("/api/orgs/" + orgId)).andExpect(jsonPath("$.translation").doesNotExist());

		// 끄면 번역본 지움 → 구단도 번역 켠 공고가 없어 지움
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 급구", deadline, false))).andExpect(status().isOk());
		translations.runBatch();
		assertThat(rows("POSTING")).isZero();
		assertThat(rows("ORG")).isZero();

		// 다시 켜고 지우면 번역도 지워짐
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 급구", deadline, true))).andExpect(status().isOk());
		translations.runBatch();
		assertThat(rows("POSTING")).isOne();
		mvc.perform(delete("/api/postings/" + id).cookie(org)).andExpect(status().isNoContent());
		assertThat(rows("POSTING")).isZero();
	}

	@Test
	void 선수_프로필은_자동_번역_월_상한에서_멈춤() throws Exception {
		CALLS.clear();
		jdbc.update("DELETE FROM translation_queue"); // 다른 테스트가 남긴 줄
		Cookie player = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"tr-player@lftall.gg","password":"Passw0rd!23","role":"PLAYER","nickname":"TrTank","agreedToTerms":true}"""))
				.andExpect(status().isCreated()).andReturn().getResponse().getCookie("lftall_session");
		String pid = JsonPath.read(mvc.perform(get("/api/players/me").cookie(player)).andReturn().getResponse()
				.getContentAsString(), "$.playerId");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR",
				 "bio":"<p>메인탱커 3년차입니다</p>",
				 "awards":[{"year":"2025","event":"오픈 디비전 시즌 2","team":"부산 배리어","result":"준우승"}],
				 "teamHistory":[{"teamName":"부산 배리어","period":"2024.03 – 현재","note":"주전 메인탱커"}]}""")).andExpect(status().isOk());
		translations.runBatch();
		assertThat(text("PLAYER", pid, "bio")).isEqualTo("<p>EN 메인탱커 3년차입니다</p>");
		// 주요 성적 · 소속 이력 (#201): 대회명 · 결과 · 메모만, 팀 이름 · 연도 · 기간은 안 보냄
		assertThat(CALLS.getLast()).containsExactly("bio", "awards.0.event", "awards.0.result", "teamHistory.0.note");
		assertThat(text("PLAYER", pid, "awards.0.result")).isEqualTo("EN 준우승");
		assertThat(text("PLAYER", pid, "teamHistory.0.note")).isEqualTo("EN 주전 메인탱커");
		mvc.perform(get("/api/players/" + pid + "?lang=en"))
				.andExpect(jsonPath("$.nickname").value("TrTank"))
				.andExpect(jsonPath("$.bio").value("<p>메인탱커 3년차입니다</p>"))
				.andExpect(jsonPath("$.translation.fields.bio").value("<p>EN 메인탱커 3년차입니다</p>"));
		mvc.perform(get("/api/players/" + pid)).andExpect(jsonPath("$.translation").doesNotExist());

		// 이번 달 비용이 상한($5)을 넘으면 → 처음 한 번은 예외(알림), 그 뒤로는 조용히 멈춤. 줄은 남음
		jdbc.update("""
				INSERT INTO translation_usage (month, cost_micros) VALUES (date_trunc('month', now() AT TIME ZONE 'UTC')::date, 5000000)
				ON CONFLICT (month) DO UPDATE SET cost_micros = 5000000""");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"bio\":\"<p>메인탱커 4년차</p>\"}")).andExpect(status().isOk());
		int before = CALLS.size();
		assertThatThrownBy(() -> translations.runBatch()).hasMessageContaining("월 상한");
		assertThat(translations.runBatch().capped()).isTrue();
		assertThat(CALLS).hasSize(before);
		// 관리자 서버 상태 (#203): 상한에 걸리면 CAPPED · 줄 1개
		assertThat(translations.overview()).satisfies(o -> {
			assertThat(o.status()).isEqualTo("CAPPED");
			assertThat(o.costMicros()).isEqualTo(5_000_000L);
			assertThat(o.capMicros()).isEqualTo(5_000_000L);
			assertThat(o.cappedAt()).isNotNull();
			assertThat(o.queued()).isOne();
			assertThat(o.translated().get(com.lftall.translate.TranslationRepository.Target.PLAYER)).isOne();
			assertThat(o.lastTranslatedAt()).isNotNull();
		});
		assertThat(jdbc.queryForObject("SELECT count(*) FROM translation_queue WHERE target_type = 'PLAYER'",
				Integer.class)).isOne();
		jdbc.update("DELETE FROM translation_usage");
		assertThat(translations.overview().status()).isEqualTo("ON");

		// 정리 차례: 번역본이 없는 프로필은 줄에 넣고 (기능 켜기 전 프로필), 없어진 프로필의 번역본은 지움
		jdbc.update("DELETE FROM translation_queue");
		jdbc.update("DELETE FROM content_translations WHERE target_type = 'PLAYER'");
		job.sweep();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM translation_queue WHERE target_type = 'PLAYER' AND target_id = ?::uuid",
				Integer.class, pid)).isOne();
		translations.runBatch();
		assertThat(text("PLAYER", pid, "bio")).isEqualTo("<p>EN 메인탱커 4년차</p>");
		jdbc.update("""
				INSERT INTO content_translations (target_type, target_id, lang, model) VALUES ('PLAYER', ?, 'en', 'fake')""",
				java.util.UUID.randomUUID());
		job.sweep();
		assertThat(rows("PLAYER")).isOne();
	}

	private int rows(String type) {
		return jdbc.queryForObject("SELECT count(*) FROM content_translations WHERE target_type = ?", Integer.class,
				type);
	}

	private String text(String type, String id, String key) {
		return jdbc.queryForObject("""
				SELECT texts ->> ? FROM content_translations WHERE target_type = ? AND target_id = ?::uuid""",
				String.class, key, type, id);
	}

	private static String form(String title, String deadline, Boolean translateEn) {
		return """
				{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"그랜드마스터",
				 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":false,
				 "discord":"tr#0001","email":"scout@tr.gg"%s,
				 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"<p>1군 로스터 메인탱커를 영입합니다.</p>","items":[""]},
				           {"id":2,"kind":"list","heading":"이런 선수를 찾습니다","body":"","items":["OWCS 본선 경험",""]}]}
				""".formatted(title, deadline, translateEn == null ? "" : ",\"translateEn\":" + translateEn);
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName))).andExpect(status().isCreated()).andReturn().getResponse()
				.getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}

}
