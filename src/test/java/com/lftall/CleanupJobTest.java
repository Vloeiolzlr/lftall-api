package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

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
import com.lftall.auth.SessionPurgeJob;
import com.lftall.org.VerifyDocPurgeJob;
import com.lftall.upload.FileStorage;

import jakarta.servlet.http.Cookie;

// 7-14 통합 테스트: 심사 끝나고 30일 지난 구단 인증 서류는 작업 한 번 뒤 파일 · 줄 모두 사라짐.
// 30일 안 · 대기 중 · 재제출에 다시 쓴 서류는 남음. 만료 세션만 지워지고 살아 있는 세션은 그대로
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CleanupJobTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	VerifyDocPurgeJob docJob;

	@Autowired
	SessionPurgeJob sessionJob;

	@Autowired
	FileStorage storage;

	@Test
	void 심사_끝나고_30일_지난_인증_서류는_삭제() throws Exception {
		Cookie org = signupOrg("cleanup-old@lftall.gg", "Cleanup Old");
		UUID doc = submitVerification(org);
		UUID orphan = uploadId(upload(org)); // 신청에 안 붙은 서류
		String key = storageKey(doc);
		assertThat(fileStatus(key)).isEqualTo(200);

		decide(doc, 31);
		ageUpload(doc, 31);
		ageUpload(orphan, 31);
		docJob.purgeDue();

		assertThat(uploadExists(doc)).isFalse();
		assertThat(uploadExists(orphan)).isFalse();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM org_verification_docs WHERE upload_id = ?", Integer.class,
				doc)).isZero();
		assertThat(fileStatus(key)).isEqualTo(404);
		// 신청 기록 · 반려 상태는 남음
		assertThat(jdbc.queryForObject("""
				SELECT v.status FROM org_verifications v JOIN orgs o ON o.id = v.org_id
				  JOIN users u ON u.id = o.owner_user_id WHERE u.email = 'cleanup-old@lftall.gg'""", String.class))
				.isEqualTo("REJECTED");
	}

	@Test
	void 기간_안이거나_대기_중이거나_다시_쓴_서류는_남김() throws Exception {
		// 심사 끝난 지 29일 → 남음
		Cookie recent = signupOrg("cleanup-recent@lftall.gg", "Cleanup Recent");
		UUID recentDoc = submitVerification(recent);
		decide(recentDoc, 29);
		ageUpload(recentDoc, 31);

		// 아직 심사 대기 → 남음
		Cookie pending = signupOrg("cleanup-pending@lftall.gg", "Cleanup Pending");
		UUID pendingDoc = submitVerification(pending);
		ageUpload(pendingDoc, 31);

		// 31일 전 반려 → 같은 파일로 재제출해 대기 중 → 남음
		Cookie reused = signupOrg("cleanup-reused@lftall.gg", "Cleanup Reused");
		String reusedUrl = upload(reused);
		mvc.perform(post("/api/orgs").cookie(reused).contentType(MediaType.APPLICATION_JSON)
				.content(form("Cleanup", reusedUrl))).andExpect(status().isOk());
		UUID reusedDoc = uploadId(reusedUrl);
		decide(reusedDoc, 31);
		ageUpload(reusedDoc, 31);
		jdbc.update("UPDATE org_verifications SET allow_resubmit = true WHERE id = (SELECT verification_id"
				+ " FROM org_verification_docs WHERE upload_id = ?)", reusedDoc);
		mvc.perform(patch("/api/orgs/me").cookie(reused).contentType(MediaType.APPLICATION_JSON)
				.content(form("Cleanup Reused", reusedUrl)))
				.andExpect(status().isOk());

		// 방금 올린, 신청에 안 붙은 서류 → 남음
		UUID fresh = uploadId(upload(recent));

		docJob.purgeDue();

		for (UUID id : new UUID[] { recentDoc, pendingDoc, reusedDoc, fresh }) {
			assertThat(uploadExists(id)).as("upload %s", id).isTrue();
			assertThat(fileStatus(storageKey(id))).isEqualTo(200);
		}
		assertThat(jdbc.queryForObject("SELECT count(*) FROM org_verification_docs WHERE upload_id = ?", Integer.class,
				reusedDoc)).isEqualTo(2);
	}

	@Test
	void 만료_세션만_정리() throws Exception {
		Cookie live = signupOrg("cleanup-session@lftall.gg", "Cleanup Session");
		UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'cleanup-session@lftall.gg'", UUID.class);
		byte[] hash = new byte[32];
		hash[0] = 7;
		UUID expired = jdbc.queryForObject("""
				INSERT INTO sessions (user_id, token_hash, created_at, last_used_at, expires_at)
				VALUES (?, ?, now() - interval '31 days', now() - interval '31 days', now() - interval '1 day')
				RETURNING id""", UUID.class, userId, hash);

		sessionJob.run();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE id = ?", Integer.class, expired)).isZero();
		mvc.perform(get("/api/auth/me").cookie(live)).andExpect(status().isOk());
	}

	/** 구단 등록 + 인증 신청 → 서류 upload id */
	private UUID submitVerification(Cookie org) throws Exception {
		String url = upload(org);
		mvc.perform(post("/api/orgs").cookie(org).contentType(MediaType.APPLICATION_JSON).content(form("Cleanup", url)))
				.andExpect(status().isOk());
		return uploadId(url);
	}

	/** 그 서류를 쓴 신청을 days 일 전에 반려 */
	private void decide(UUID upload, int days) {
		jdbc.update("""
				UPDATE org_verifications SET status = 'REJECTED', decided_at = now() - make_interval(days => ?)
				 WHERE id IN (SELECT verification_id FROM org_verification_docs WHERE upload_id = ?)""", days, upload);
	}

	private void ageUpload(UUID upload, int days) {
		jdbc.update("UPDATE uploads SET created_at = now() - make_interval(days => ?) WHERE id = ?", days, upload);
	}

	private boolean uploadExists(UUID id) {
		return jdbc.queryForObject("SELECT count(*) FROM uploads WHERE id = ?", Integer.class, id) > 0;
	}

	private String storageKey(UUID id) {
		return jdbc.queryForObject("SELECT storage_key FROM uploads WHERE id = ?", String.class, id);
	}

	/** 비공개 버킷 파일을 서명 URL 로 열어 봄 (없으면 404) */
	private int fileStatus(String key) throws Exception {
		try (HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
			return http.send(HttpRequest.newBuilder(URI.create(storage.signedUrl(key, Duration.ofMinutes(1)))).GET()
					.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
		}
	}

	private static UUID uploadId(String url) {
		return UUID.fromString(url.substring(url.lastIndexOf('/') + 1));
	}

	private static String form(String name, String verifyFileUrl) {
		return """
				{"name":"%s","level":"PRO","game":"OW2","league":"AMATEUR","region":"KR","founded":"2023",
				 "intro":"cleanup test","discord":"cleanup#0001","email":"cleanup@lftall.gg","links":[],
				 "verify":"BUSINESS","verifyRef":"220-81-12345","verifyFileUrl":"%s"}
				""".formatted(name, verifyFileUrl);
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private String upload(Cookie who) throws Exception {
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "biz.pdf", "application/octet-stream",
						"%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes()))
				.param("purpose", "VERIFY_DOC").cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

}
