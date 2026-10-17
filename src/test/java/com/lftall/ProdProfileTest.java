package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

// 운영(prod) 프로필 (8-1): 환경 변수를 다 넣으면 뜨고, 빠지면 DB 에 붙기 전에 이름을 적고 멈춤
class ProdProfileTest {

	// 가짜지만 형식은 맞는 운영 값. DB · 저장소 주소 · 디스코드 · 메일은 TestcontainersConfiguration 이 테스트용으로 덮어씀 (저장소 키는 여기서 테스트 RustFS 값)
	static final String SECRET = "test-secret-0123456789-0123456789-0123456789";

	@Nested
	@SpringBootTest(properties = {
			"DB_URL=jdbc:postgresql://pgbouncer:6432/lftall?prepareThreshold=0",
			"FLYWAY_URL=jdbc:postgresql://postgres:5432/lftall",
			"DB_USERNAME=lftall", "DB_PASSWORD=x",
			"GOOGLE_CLIENT_ID=g", "GOOGLE_CLIENT_SECRET=g", "DISCORD_CLIENT_ID=d", "DISCORD_CLIENT_SECRET=d",
			"DISCORD_BOT_TOKEN=bot", "DISCORD_HOME_GUILD_ID=100000000000000777",
			"MAIL_HOST=smtp.example.com", "MAIL_USERNAME=m", "MAIL_PASSWORD=m",
			"OAUTH_COOKIE_SECRET=" + SECRET, "ADMIN_TOTP_KEY=" + SECRET, "WEB_PROXY_KEY=" + SECRET,
			"STORAGE_ENDPOINT=https://example.r2.cloudflarestorage.com", "STORAGE_REGION=us-east-1",
			"STORAGE_ACCESS_KEY=lftall", "STORAGE_SECRET_KEY=lftall-local-secret", // 테스트 RustFS 키
			"STORAGE_PUBLIC_BASE_URL=https://files.lftall.com" })
	@ActiveProfiles("prod")
	@Import(TestcontainersConfiguration.class)
	class 환경_변수를_다_넣으면 {

		@Autowired
		Environment env;

		@Test
		void 운영_설정으로_뜬다() {
			assertThat(env.getProperty("lftall.auth.cookie-domain")).isEqualTo(".lftall.com");
			assertThat(env.getProperty("lftall.auth.cookie-secure")).isEqualTo("true");
			assertThat(env.getProperty("lftall.web-url")).isEqualTo("https://lftall.com");
			assertThat(env.getProperty("lftall.api-url")).isEqualTo("https://api.lftall.com");
			assertThat(env.getProperty("server.forward-headers-strategy")).isEqualTo("native");
			assertThat(env.getProperty("lftall.web-proxy-key")).isEqualTo(SECRET);
		}

	}

	@Test
	void 환경_변수가_빠지면_시작하지_않는다() {
		// 명령줄 값이 PC 의 .env · 환경 변수보다 우선 → 어느 PC 에서든 DB_URL 은 빈 값, 비밀 키는 짧은 값
		assertThatThrownBy(() -> new SpringApplicationBuilder(LftallApiApplication.class)
				.profiles("prod")
				.run("--DB_URL=", "--ADMIN_TOTP_KEY=short"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("운영(prod) 설정이 덜 됐어요")
				.hasMessageContaining("DB_URL")
				.hasMessageContaining("ADMIN_TOTP_KEY 는 32글자 이상");
	}

}
