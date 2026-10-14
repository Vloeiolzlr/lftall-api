package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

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

// 2단계-2 통합 테스트: 이미지 올리기 → 공개 주소로 열림 / 인증 서류 → 관리자만 서명 URL / 크기 · 형식 · 용도 에러
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class UploadFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	final HttpClient http = HttpClient.newHttpClient();

	@Test
	void 이미지_올리면_공개_주소로_열림() throws Exception {
		Cookie me = signup("upload-img@lftall.gg");
		byte[] png = png(64, 48);

		String body = mvc.perform(upload("AVATAR", "내 사진.png", png).cookie(me))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		String url = JsonPath.read(body, "$.url");

		// 저장소에서 로그인 없이 바로 열림 + 기록에 가로 · 세로
		HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(url)).build(),
				HttpResponse.BodyHandlers.ofByteArray());
		assertThat(res.statusCode()).isEqualTo(200);
		assertThat(res.body()).isEqualTo(png);
		Map<String, Object> row = jdbc.queryForMap(
				"SELECT purpose, is_private, content_type, width, height FROM uploads WHERE storage_key = ?",
				url.substring(url.indexOf("avatar/")));
		assertThat(row).containsEntry("purpose", "AVATAR").containsEntry("is_private", false)
				.containsEntry("content_type", "image/png").containsEntry("width", 64).containsEntry("height", 48);
	}

	@Test
	void 인증_서류는_관리자만_서명_URL() throws Exception {
		Cookie org = signup("upload-doc@lftall.gg");
		byte[] pdf = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes();

		String body = mvc.perform(upload("VERIFY_DOC", "사업자등록증.pdf", pdf).cookie(org))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		String url = JsonPath.read(body, "$.url");
		assertThat(url).startsWith("http://localhost:8080/api/admin/uploads/");
		String path = URI.create(url).getPath();

		// 올린 본인(관리자 아님) → 404
		mvc.perform(get(path).cookie(org)).andExpect(status().isNotFound());

		// 관리자 → 302 서명 URL → 열림
		Cookie admin = signup("upload-admin@lftall.gg");
		jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = 'upload-admin@lftall.gg'");
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, joined_at)
				SELECT id, '업로드', email, 'OPERATOR', 'ACTIVE', now() FROM users WHERE email = 'upload-admin@lftall.gg'""");
		String signed = mvc.perform(get(path).cookie(admin))
				.andExpect(status().isFound())
				.andReturn().getResponse().getHeader("Location");
		HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(signed)).build(),
				HttpResponse.BodyHandlers.ofByteArray());
		assertThat(res.statusCode()).isEqualTo(200);
		assertThat(res.body()).isEqualTo(pdf);

		// 서명 없이 비공개 버킷 주소 → 403
		String unsigned = signed.substring(0, signed.indexOf('?'));
		assertThat(http.send(HttpRequest.newBuilder(URI.create(unsigned)).build(),
				HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
	}

	@Test
	void 크기_형식_용도_로그인_에러() throws Exception {
		Cookie me = signup("upload-err@lftall.gg");

		// 프로필 사진 5MB 넘음
		byte[] big = new byte[5 * 1024 * 1024 + 1];
		System.arraycopy(png(1, 1), 0, big, 0, 8);
		mvc.perform(upload("AVATAR", "big.png", big).cookie(me))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));

		// GIF · 이름만 .png 인 텍스트 → 안 받음
		mvc.perform(upload("AVATAR", "a.gif", "GIF89a......".getBytes()).cookie(me))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));
		mvc.perform(upload("ORG_LOGO", "fake.png", "hello".getBytes()).cookie(me))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));

		// 이미지 용도에 PDF → 안 받음
		mvc.perform(upload("POSTING_IMAGE", "a.pdf", "%PDF-1.7".getBytes()).cookie(me))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"));

		// 용도 빠짐 · 틀림 · 배너(관리자 주소 전용)
		for (String p : new String[] { null, "LOGO", "BANNER" }) {
			mvc.perform(upload(p, "a.png", png(1, 1)).cookie(me))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_PURPOSE"));
		}

		// 로그인 안 함 → 401
		mvc.perform(upload("AVATAR", "a.png", png(1, 1)))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	private Cookie signup(String email) throws Exception {
		String json = """
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, email.substring(0, email.indexOf('@')));
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(json))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder upload(
			String purpose, String name, byte[] bytes) {
		var req = multipart("/api/uploads").file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
		return purpose == null ? req : req.param("purpose", purpose);
	}

	private static byte[] png(int w, int h) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out);
		return out.toByteArray();
	}

}
