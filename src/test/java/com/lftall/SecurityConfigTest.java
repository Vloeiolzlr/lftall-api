package com.lftall;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;


// 권한 규칙: 관리자 API 는 비관리자에게 404, 나머지는 401 · 403, 모두 { code, message }
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SecurityConfigTest {

	@Autowired
	MockMvc mvc;

	@Test
	void 비로그인으로_관리자_API를_부르면_404() throws Exception {
		mvc.perform(get("/api/admin/me"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	@WithMockUser(roles = "PLAYER")
	void 선수가_관리자_API를_부르면_404() throws Exception {
		mvc.perform(get("/api/admin/me"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	void 비로그인으로_쓰기_API를_부르면_401() throws Exception {
		mvc.perform(post("/api/postings"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	void 틀린_세션_토큰은_비로그인으로_본다() throws Exception {
		mvc.perform(post("/api/postings").header("Authorization", "Bearer not-a-real-token"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void 헬스체크는_열려_있다() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(status().isOk());
	}

}
