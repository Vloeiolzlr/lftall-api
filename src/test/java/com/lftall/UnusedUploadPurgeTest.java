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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.lftall.upload.FileStorage;
import com.lftall.upload.UnusedUploadPurgeJob;

import jakarta.servlet.http.Cookie;

// 8-6 통합 테스트: 프로필 사진을 바꾸면 헤더 정보(/api/auth/me)에 새 사진.
// 하루 지난 안 쓰는 공개 파일은 작업 한 번 뒤 파일 · 줄 모두 사라지고, 쓰는 파일 · 방금 올린 파일은 남음.
// uploads 기록 없이 저장소에만 남은 파일도 지움 (기록 있는 파일은 남김)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class UnusedUploadPurgeTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	UnusedUploadPurgeJob job;

	@Autowired
	FileStorage storage;

	@Test
	void 바꾼_프로필_사진은_하루_뒤_삭제_쓰는_사진은_헤더에() throws Exception {
		Cookie me = signupPlayer("purge-p@lftall.gg", "PurgeP");
		mvc.perform(get("/api/auth/me").cookie(me)).andExpect(status().isOk())
				.andExpect(jsonPath("$.user.avatarUrl").doesNotExist());

		String oldAvatar = upload(me, "AVATAR");
		setAvatar(me, oldAvatar);
		String newAvatar = upload(me, "AVATAR");
		setAvatar(me, newAvatar);
		String unsaved = upload(me, "HIGHLIGHT"); // 올리고 저장 안 함
		String fresh = upload(me, "AVATAR"); // 방금 올림 (아직 저장 전일 수 있음)
		mvc.perform(get("/api/auth/me").cookie(me)).andExpect(jsonPath("$.user.avatarUrl").value(newAvatar));

		for (String url : new String[] { oldAvatar, newAvatar, unsaved }) {
			jdbc.update("UPDATE uploads SET created_at = now() - interval '2 days' WHERE ? LIKE '%' || storage_key", url);
		}
		assertThat(fileStatus(oldAvatar)).isEqualTo(200);

		job.purgeDue();

		assertThat(uploadExists(oldAvatar)).isFalse();
		assertThat(uploadExists(unsaved)).isFalse();
		assertThat(fileStatus(oldAvatar)).isEqualTo(404);
		assertThat(fileStatus(unsaved)).isEqualTo(404);
		for (String url : new String[] { newAvatar, fresh }) {
			assertThat(uploadExists(url)).as(url).isTrue();
			assertThat(fileStatus(url)).as(url).isEqualTo(200);
		}
	}

	@Test
	void 기록_없는_파일은_삭제_기록_있는_파일은_남김() throws Exception {
		Cookie me = signupPlayer("purge-s@lftall.gg", "PurgeS");
		String recorded = upload(me, "AVATAR");
		// 저장소에만 있는 파일 (파일 저장 직후 서버가 꺼진 경우). 다른 테스트 파일을 건드리지 않게 이 테스트 폴더만 훑음
		String prefix = "stray-" + UUID.randomUUID() + "/";
		storage.put(false, prefix + "a.png", new byte[] { 1 }, "image/png");
		storage.put(true, prefix + "b.pdf", new byte[] { 1 }, "application/pdf");
		String recordedKey = recorded.substring(recorded.indexOf("avatar/"));

		assertThat(job.purgeStrays(Instant.now().plusSeconds(60), prefix)).isEqualTo(2);
		assertThat(storage.keysOlderThan(false, prefix, Instant.now().plusSeconds(60))).isEmpty();
		assertThat(storage.keysOlderThan(true, prefix, Instant.now().plusSeconds(60))).isEmpty();
		// 기록 있는 파일은 기간이 지나도 남음
		assertThat(job.purgeStrays(Instant.now().plusSeconds(60), recordedKey)).isZero();
		assertThat(fileStatus(recorded)).isEqualTo(200);
		assertThat(storage.keysOlderThan(false, recordedKey, Instant.now().plusSeconds(60))).containsExactly(recordedKey);
	}

	@Test
	void 기록_있는_파일이_한도보다_많아도_뒤쪽_기록_없는_파일을_삭제() throws Exception {
		signupPlayer("purge-l@lftall.gg", "PurgeL");
		UUID owner = jdbc.queryForObject("SELECT id FROM users WHERE email = 'purge-l@lftall.gg'", UUID.class);
		// 이름 순으로 기록 있는 파일 3개가 앞, 기록 없는 파일이 맨 뒤. 한도 2 로 돌림 (#120: 예전엔 앞 2개만 보고 끝)
		String prefix = "limit-" + UUID.randomUUID() + "/";
		for (String name : new String[] { "a.png", "b.png", "c.png" }) {
			storage.put(false, prefix + name, new byte[] { 1 }, "image/png");
			jdbc.update("""
					INSERT INTO uploads (owner_user_id, purpose, storage_key, content_type, size_bytes)
					VALUES (?, 'AVATAR', ?, 'image/png', 1)""", owner, prefix + name);
		}
		storage.put(false, prefix + "z.png", new byte[] { 1 }, "image/png");

		assertThat(job.purgeStrays(Instant.now().plusSeconds(60), prefix, 2)).isEqualTo(1);
		assertThat(storage.keysOlderThan(false, prefix, Instant.now().plusSeconds(60)))
				.containsExactly(prefix + "a.png", prefix + "b.png", prefix + "c.png");
	}

	private void setAvatar(Cookie me, String url) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"avatarUrl\":\"" + url + "\"}"))
				.andExpect(status().isOk());
	}

	private boolean uploadExists(String url) {
		return jdbc.queryForObject("SELECT count(*) FROM uploads WHERE ? LIKE '%' || storage_key", Integer.class, url) > 0;
	}

	/** 공개 주소로 열어 봄 (없으면 404) */
	private static int fileStatus(String url) throws Exception {
		try (HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
			return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.discarding())
					.statusCode();
		}
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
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
