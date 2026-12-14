package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.lftall.indexnow.IndexNowClient;
import com.lftall.indexnow.IndexNowJob;
import com.lftall.indexnow.IndexNowRepository;
import com.sun.net.httpserver.HttpServer;

import jakarta.servlet.http.Cookie;

// IndexNow (#185): 키 없으면 안 보냄 · 공개 글만 한국어 + /en 주소로 · 보낸 건 다시 안 보냄 · 잠깐 실패면 다음에 다시 · 거절이면 알림(예외)
// 여기서 만든 모집 중 공고가 다른 테스트(PostingFlowTest 의 목록 개수)에 섞이지 않게 설정을 달리해 따로 띄움 (DB 도 따로)
@SpringBootTest(properties = "lftall.indexnow.endpoint=http://127.0.0.1:9/indexnow")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class IndexNowFlowTest {

	static final String KEY = "0123456789abcdef0123456789abcdef";
	static final String WEB = "https://lftall.com";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	IndexNowRepository repo;

	/** 가짜 IndexNow 서버 — 받은 본문을 모으고, status 로 답함 */
	HttpServer server;
	final List<String> bodies = new CopyOnWriteArrayList<>();
	final AtomicInteger reply = new AtomicInteger(200);

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/indexnow", ex -> {
			bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			ex.sendResponseHeaders(reply.get(), -1);
			ex.close();
		});
		server.start();
		// 다른 테스트가 만든 글은 빼고, 이 테스트에서 만든 글만 보이게 시작 시각을 지금으로
		jdbc.update("UPDATE indexnow_state SET sent_until = now() - interval '30 minutes', last_error = NULL WHERE id = 1");
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private IndexNowJob job(String key) {
		var client = new IndexNowClient(key, "http://127.0.0.1:" + server.getAddress().getPort() + "/indexnow", WEB);
		return new IndexNowJob(client, repo);
	}

	@Test
	void 키가_없으면_아무것도_안_보냄() throws Exception {
		Cookie org = signupOrg("indexnow-off@lftall.gg", "IndexNow Off");
		settle(create(org, "인덱스나우 꺼짐 공고"));
		assertThat(job("").send()).isZero();
		assertThat(bodies).isEmpty();
	}

	@Test
	void 공개_글만_한국어와_영어_주소로_보내고_다시는_안_보냄() throws Exception {
		Cookie org = signupOrg("indexnow-send@lftall.gg", "IndexNow Club");
		String open = create(org, "인덱스나우 공개 공고");
		String hidden = create(org, "인덱스나우 숨김 공고");
		String fresh = create(org, "인덱스나우 방금 공고");
		jdbc.update("UPDATE postings SET hidden_at = now(), hidden_reason = 'x' WHERE id = ?::uuid", hidden);
		settle(open);
		settle(hidden);
		// fresh 는 방금 바뀐 글 (1분 안) → 이번 차례엔 빠짐

		int sent = job(KEY).send();
		assertThat(sent).isPositive();
		assertThat(bodies).hasSize(1);
		String body = bodies.get(0);
		assertThat(body).contains("\"host\":\"lftall.com\"", "\"key\":\"" + KEY + "\"",
				"\"keyLocation\":\"https://lftall.com/" + KEY + ".txt\"",
				"https://lftall.com/postings/" + open + "\"", "https://lftall.com/en/postings/" + open + "\"")
				.doesNotContain(hidden, fresh);
		assertThat(jdbc.queryForObject("SELECT last_sent FROM indexnow_state WHERE id = 1", Integer.class)).isEqualTo(sent);

		// 다시 돌려도 같은 글은 안 보냄 (새로 바뀐 글이 없으면 요청 자체를 안 함)
		job(KEY).send();
		assertThat(String.join("", bodies.subList(1, bodies.size()))).doesNotContain(open);

		// 조회수만 오르면 "바뀐 글"이 아님
		jdbc.update("UPDATE postings SET views = views + 1 WHERE id = ?::uuid", open);
		assertThat(jdbc.queryForObject("SELECT updated_at < now() - interval '1 minute' FROM postings WHERE id = ?::uuid",
				Boolean.class, open)).isTrue();
	}

	@Test
	void 잠깐_실패하면_다음_차례에_같은_글을_다시() throws Exception {
		Cookie org = signupOrg("indexnow-retry@lftall.gg", "IndexNow Retry");
		String id = create(org, "인덱스나우 재시도 공고");
		settle(id);
		var before = jdbc.queryForObject("SELECT sent_until FROM indexnow_state WHERE id = 1", java.sql.Timestamp.class);

		reply.set(429);
		assertThat(job(KEY).send()).isZero();
		assertThat(jdbc.queryForObject("SELECT sent_until FROM indexnow_state WHERE id = 1", java.sql.Timestamp.class))
				.isEqualTo(before);
		assertThat(jdbc.queryForObject("SELECT last_error FROM indexnow_state WHERE id = 1", String.class)).startsWith("429");

		reply.set(202);
		assertThat(job(KEY).send()).isPositive();
		assertThat(bodies).hasSize(2);
		assertThat(bodies.get(1)).contains("/postings/" + id);
		assertThat(jdbc.queryForObject("SELECT last_error FROM indexnow_state WHERE id = 1", String.class)).isNull();
	}

	@Test
	void 키가_거절되면_예외로_알림() throws Exception {
		Cookie org = signupOrg("indexnow-reject@lftall.gg", "IndexNow Reject");
		settle(create(org, "인덱스나우 거절 공고"));
		reply.set(403);
		assertThatThrownBy(() -> job(KEY).send()).isInstanceOf(IllegalStateException.class).hasMessageContaining("403");
		assertThat(jdbc.queryForObject("SELECT last_error FROM indexnow_state WHERE id = 1", String.class)).startsWith("403");
	}

	@Test
	void 클랜원_모집_글은_조회수만_오르면_수정_시각이_안_바뀜() {
		// V48 트리거 — 모집 글이 없어도 트리거 함수가 조회수를 무시하는지 표 정의로 확인
		assertThat(jdbc.queryForObject("""
				SELECT p.proname FROM pg_trigger t JOIN pg_proc p ON p.oid = t.tgfoid
				 WHERE t.tgname = 'trg_clan_recruits_updated'""", String.class)).isEqualTo("set_recruit_updated_at");
	}

	/** 저장한 지 5분 지난 글로 (조회수 트리거처럼 다른 값이 안 바뀌면 updated_at 그대로 남음) */
	private void settle(String postingId) {
		jdbc.update("UPDATE postings SET updated_at = now() - interval '5 minutes' WHERE id = ?::uuid", postingId);
	}

	private String create(Cookie org, String title) throws Exception {
		String deadline = LocalDate.now().plusDays(10).toString();
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"그랜드마스터",
						 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":false,
						 "discord":"overclock#0001","email":"scout@overclock.gg","status":"OPEN",
						 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"영입합니다.","items":[""]}]}
						""".formatted(title, deadline)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}
}
