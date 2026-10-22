package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.application.ApplyAnswerPurgeJob;

import jakarta.servlet.http.Cookie;

// #102 지원서 질문: 공고에 질문 만들기 · 검사 → 답 + 동의로 지원 → 구단이 답 · 파일을 봄 → 취소 · 마감 90일 뒤 삭제
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApplyQuestionFlowTest {

	private static final String QUESTIONS = """
			[{"type":"SHORT","title":"본명","required":true},
			 {"id":"pos","type":"CHOICE","title":"주 포지션","options":["탱커","딜러","힐러",""],"allowOther":true,"required":true},
			 {"id":"tier","type":"FILE","title":"티어 캡처","help":"최근 3시즌","maxFiles":2,"required":true},
			 {"id":"birth","type":"DATE","title":"생년월일"},
			 {"id":"heroes","type":"MULTI","title":"자신 있는 영웅","options":["라인하르트","시그마","윈스턴"]}]""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ApplyAnswerPurgeJob purgeJob;

	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE '%Quest%')");
	}

	@Test
	void 질문_만들기_검사() throws Exception {
		Cookie org = signupOrg("quest-org@lftall.gg", "Quest Make");
		String id = createPosting(org, QUESTIONS);

		// 상세: 질문 순서대로 · 빈 id 는 새로 · 빈 선택지 버림 · required 항상 · 종류별 칸만
		mvc.perform(get("/api/postings/" + id))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.questions.length()").value(5))
				.andExpect(jsonPath("$.questions[0].id").value(startsWith("q")))
				.andExpect(jsonPath("$.questions[0].required").value(true))
				.andExpect(jsonPath("$.questions[0].options").doesNotExist())
				.andExpect(jsonPath("$.questions[1].options.length()").value(3))
				.andExpect(jsonPath("$.questions[1].allowOther").value(true))
				.andExpect(jsonPath("$.questions[2].maxFiles").value(2))
				.andExpect(jsonPath("$.questions[2].help").value("최근 3시즌"))
				.andExpect(jsonPath("$.questions[3].required").value(false))
				.andExpect(jsonPath("$.questions[4].allowOther").value(false));

		// 질문 없이 수정(옛 화면) → 그대로 · 빈 배열 → 지움
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(null))).andExpect(status().isOk());
		mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.questions.length()").value(5));
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("[]"))).andExpect(status().isOk());
		mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.questions.length()").value(0));

		// 휴대폰 질문 → 400 PHONE_NOT_ALLOWED (제목 · 설명 모두)
		badQuestions(org, id, "[{\"type\":\"SHORT\",\"title\":\"휴대폰 번호\"}]", "PHONE_NOT_ALLOWED");
		badQuestions(org, id, "[{\"type\":\"SHORT\",\"title\":\"연락처\",\"help\":\"전화번호를 적어 주세요\"}]",
				"PHONE_NOT_ALLOWED");
		// 선택지 없는 고르기 · 모르는 종류 · 파일 6개 · 같은 id · 31개 → 400
		badQuestions(org, id, "[{\"type\":\"CHOICE\",\"title\":\"포지션\",\"options\":[]}]", "VALIDATION_FAILED");
		badQuestions(org, id, "[{\"type\":\"PHONE\",\"title\":\"번호\"}]", "VALIDATION_FAILED");
		badQuestions(org, id, "[{\"type\":\"FILE\",\"title\":\"캡처\",\"maxFiles\":6}]", "VALIDATION_FAILED");
		badQuestions(org, id, "[{\"id\":\"a\",\"type\":\"SHORT\",\"title\":\"x\"},{\"id\":\"a\",\"type\":\"LONG\",\"title\":\"y\"}]",
				"VALIDATION_FAILED");
		badQuestions(org, id, "[" + "{\"type\":\"SHORT\",\"title\":\"x\"},".repeat(30) + "{\"type\":\"SHORT\",\"title\":\"x\"}]",
				"VALIDATION_FAILED");
	}

	@Test
	void 답과_동의로_지원_구단과_본인만_파일() throws Exception {
		Cookie org = signupOrg("quest-org-a@lftall.gg", "Quest Alpha");
		Cookie other = signupOrg("quest-org-b@lftall.gg", "Quest Bravo");
		Cookie player = signupPlayer("quest-player@lftall.gg", "QuestTank");
		Cookie stranger = signupPlayer("quest-stranger@lftall.gg", "QuestOther");
		completeProfile(player);
		String postingId = createPosting(org, QUESTIONS);
		String base = "/api/postings/" + postingId + "/applications";
		String q0 = JsonPath.read(mvc.perform(get("/api/postings/" + postingId)).andReturn().getResponse()
				.getContentAsString(), "$.questions[0].id");

		String file1 = uploadApplyFile(player);
		String file2 = uploadApplyFile(player);
		String strangerFile = uploadApplyFile(stranger);
		assertThat(file1).startsWith("http://localhost:8080/api/applications/files/");

		// 동의 없음 → 400 CONSENT_REQUIRED
		mvc.perform(apply(player, base, answers(q0, "홍길동", "탱커", file1), false))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));
		// 필수 질문(파일) 빠짐 → 400 ANSWER_REQUIRED
		mvc.perform(apply(player, base, "[{\"questionId\":\"" + q0 + "\",\"value\":\"홍길동\"},"
				+ "{\"questionId\":\"pos\",\"value\":\"탱커\"}]", true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("ANSWER_REQUIRED"));
		// 공고에 없는 질문 → 409 QUESTIONS_CHANGED
		mvc.perform(apply(player, base, "[{\"questionId\":\"gone\",\"value\":\"x\"}]", true))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("QUESTIONS_CHANGED"));
		// 답에 휴대폰 번호 → 400 PHONE_NOT_ALLOWED
		mvc.perform(apply(player, base, answers(q0, "홍길동 010-1234-5678", "탱커", file1), true))
				.andExpect(jsonPath("$.code").value("PHONE_NOT_ALLOWED"));
		// 남이 올린 파일 · 아무 주소 → 400 INVALID_UPLOAD
		mvc.perform(apply(player, base, answers(q0, "홍길동", "탱커", strangerFile), true))
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		mvc.perform(apply(player, base, answers(q0, "홍길동", "탱커", "https://evil.example/x.png"), true))
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		// 선택지에 없는 값은 기타 칸 → 됨 (allowOther). 날짜 형식이 틀리면 400
		mvc.perform(apply(player, base, plus(answers(q0, "홍길동", "탱커", file1),
				"{\"questionId\":\"birth\",\"value\":\"2008/03/01\"}"), true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

		// 지원 → 201
		String ok = plus(answers(q0, "홍길동", "메인 탱 + 서브 딜", file1 + "\",\"" + file2),
				"{\"questionId\":\"birth\",\"value\":\"2008-03-01\"},{\"questionId\":\"heroes\",\"values\":[\"시그마\",\"윈스턴\"]}");
		mvc.perform(apply(player, base, ok, true)).andExpect(status().isCreated());

		// 구단이 질문 제목을 바꿔도 이미 낸 답은 그때 제목
		String changed = QUESTIONS.replace("\"본명\"", "\"성함\"").replace("{\"type\":\"SHORT\"",
				"{\"id\":\"" + q0 + "\",\"type\":\"SHORT\"");
		mvc.perform(patch("/api/postings/" + postingId).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(changed))).andExpect(status().isOk());

		// 내 지원 · 구단 목록: 질문 순서 · 질문 글 사본 · 파일 주소
		mvc.perform(get(base + "/me").cookie(player))
				.andExpect(jsonPath("$.answers.length()").value(5))
				.andExpect(jsonPath("$.answers[0].title").value("본명"))
				.andExpect(jsonPath("$.answers[0].value").value("홍길동"));
		String orgBase = "/api/org/postings/" + postingId + "/applications";
		mvc.perform(get(orgBase).cookie(org))
				.andExpect(jsonPath("$[0].answers.length()").value(5))
				.andExpect(jsonPath("$[0].answers[0].type").value("SHORT"))
				.andExpect(jsonPath("$[0].answers[0].title").value("본명"))
				.andExpect(jsonPath("$[0].answers[1].value").value("메인 탱 + 서브 딜"))
				.andExpect(jsonPath("$[0].answers[2].values[0]").value(file1))
				.andExpect(jsonPath("$[0].answers[2].values.length()").value(2))
				.andExpect(jsonPath("$[0].answers[3].value").value("2008-03-01"))
				.andExpect(jsonPath("$[0].answers[4].values[1]").value("윈스턴"))
				.andExpect(jsonPath("$[0].answersPurgedAt").doesNotExist());
		assertThat(jdbc.queryForObject("SELECT consented_at IS NOT NULL FROM applications WHERE posting_id = ?::uuid",
				Boolean.class, postingId)).isTrue();

		// 파일: 올린 본인 · 받은 구단 → 302 서명 URL. 다른 구단 · 다른 선수 → 404, 비로그인 → 401
		String path = URI.create(file1).getPath();
		mvc.perform(get(path).cookie(player)).andExpect(status().isFound()).andExpect(header().exists("Location"));
		mvc.perform(get(path).cookie(org)).andExpect(status().isFound());
		mvc.perform(get(path).cookie(other)).andExpect(status().isNotFound());
		mvc.perform(get(path).cookie(stranger)).andExpect(status().isNotFound());
		mvc.perform(get(path)).andExpect(status().isUnauthorized());
		// 아직 지원에 안 쓴 파일은 올린 본인만
		mvc.perform(get(URI.create(strangerFile).getPath()).cookie(stranger)).andExpect(status().isFound());
		mvc.perform(get(URI.create(strangerFile).getPath()).cookie(org)).andExpect(status().isNotFound());

		// 질문 없는 공고는 지금처럼 메시지만 (동의 없어도 됨) · 답은 빠짐
		String plain = createPosting(org, null);
		mvc.perform(post("/api/postings/" + plain + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"안녕하세요\"}"))
				.andExpect(status().isCreated());
		mvc.perform(get("/api/postings/" + plain + "/applications/me").cookie(player))
				.andExpect(jsonPath("$.answers").doesNotExist());
	}

	@Test
	void 취소하면_답_삭제_마감_90일_뒤_답과_파일_삭제() throws Exception {
		Cookie org = signupOrg("quest-org-p@lftall.gg", "Quest Purge");
		Cookie player = signupPlayer("quest-player-p@lftall.gg", "QuestPurge");
		completeProfile(player);
		String postingId = createPosting(org, QUESTIONS);
		String base = "/api/postings/" + postingId + "/applications";
		String q0 = JsonPath.read(mvc.perform(get("/api/postings/" + postingId)).andReturn().getResponse()
				.getContentAsString(), "$.questions[0].id");
		String file1 = uploadApplyFile(player);
		String unused = uploadApplyFile(player);

		// 취소 → 답 바로 지움
		mvc.perform(apply(player, base, answers(q0, "홍길동", "탱커", file1), true)).andExpect(status().isCreated());
		mvc.perform(delete(base + "/me").cookie(player)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT answers IS NULL AND answers_purged_at IS NOT NULL FROM applications
				 WHERE posting_id = ?::uuid AND canceled_at IS NOT NULL""", Boolean.class, postingId)).isTrue();

		// 다시 지원 → 마감 후 90일 안이면 그대로, 지나면 답 삭제
		mvc.perform(apply(player, base, answers(q0, "홍길동", "탱커", file1), true)).andExpect(status().isCreated());
		mvc.perform(patch("/api/postings/" + postingId + "/close").cookie(org)).andExpect(status().isNoContent());
		jdbc.update("UPDATE uploads SET created_at = now() - interval '2 days' WHERE purpose = 'APPLY_FILE'"
				+ " AND owner_user_id = (SELECT id FROM users WHERE email = 'quest-player-p@lftall.gg')");
		jdbc.update("UPDATE postings SET closed_at = now() - interval '89 days' WHERE id = ?::uuid", postingId);
		purgeJob.purgeAnswers();
		purgeJob.purgeFiles();
		String orgBase = "/api/org/postings/" + postingId + "/applications";
		mvc.perform(get(orgBase).cookie(org)).andExpect(jsonPath("$[0].answers.length()").value(3));
		// 답에 쓴 파일은 남고, 안 쓴 파일(하루 지남)은 지움
		assertThat(applyFileExists(file1)).isTrue();
		assertThat(applyFileExists(unused)).isFalse();

		jdbc.update("UPDATE postings SET closed_at = now() - interval '91 days' WHERE id = ?::uuid", postingId);
		assertThat(purgeJob.purgeAnswers()).isGreaterThanOrEqualTo(1);
		mvc.perform(get(orgBase).cookie(org))
				.andExpect(jsonPath("$[0].answers").doesNotExist())
				.andExpect(jsonPath("$[0].answersPurgedAt").exists())
				.andExpect(jsonPath("$[0].nickname").value("QuestPurge"));
		purgeJob.purgeFiles();
		assertThat(applyFileExists(file1)).isFalse();
		mvc.perform(get(URI.create(file1).getPath()).cookie(player)).andExpect(status().isNotFound());
	}

	@Test
	void 관리자_주소로는_지원서_파일을_못_봄() throws Exception {
		Cookie player = signupPlayer("quest-player-x@lftall.gg", "QuestAdminX");
		String file = uploadApplyFile(player);
		String id = file.substring(file.lastIndexOf('/') + 1);
		Cookie admin = signupPlayer("quest-admin@lftall.gg", "QuestAdmin");
		jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = 'quest-admin@lftall.gg'");
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, joined_at)
				SELECT id, '지원서', email, 'OPERATOR', 'ACTIVE', now() FROM users WHERE email = 'quest-admin@lftall.gg'""");
		mvc.perform(get("/api/admin/uploads/" + id).cookie(admin)).andExpect(status().isNotFound());
		mvc.perform(get("/api/applications/files/" + id).cookie(admin)).andExpect(status().isNotFound());
	}

	// ─────────── 도우미 ───────────

	private boolean applyFileExists(String url) {
		String id = url.substring(url.lastIndexOf('/') + 1);
		return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM uploads WHERE id = ?::uuid)", Boolean.class, id);
	}

	/** 본명(q0) · 포지션 · 티어 캡처(files 는 "a\",\"b" 로 여러 개) */
	private static String answers(String q0, String name, String pos, String files) {
		return """
				[{"questionId":"%s","value":"%s"},{"questionId":"pos","value":"%s"},
				 {"questionId":"tier","values":["%s"]}]""".formatted(q0, name, pos, files);
	}

	/** 답 배열 끝에 답 더하기 */
	private static String plus(String answers, String more) {
		return answers.substring(0, answers.lastIndexOf(']')) + "," + more + "]";
	}

	private RequestBuilder apply(Cookie who, String url, String answers, boolean consent) {
		return post(url).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"\",\"answers\":" + answers + ",\"consent\":" + consent + "}");
	}

	private void badQuestions(Cookie org, String id, String questions, String code) throws Exception {
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(questions)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value(code));
	}

	private String uploadApplyFile(Cookie who) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "tier.png", "image/png", out.toByteArray()))
				.param("purpose", "APPLY_FILE").cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	private static String form(String questions) {
		return """
				{"title":"영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"quest#0001","blocks":[]%s}"""
				.formatted(questions == null ? "" : ",\"questions\":" + questions);
	}

	private String createPosting(Cookie org, String questions) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(questions)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private void completeProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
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
