package com.lftall;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
	}

	// 파일 저장소 (compose.yaml 과 같은 RustFS)
	@Bean
	GenericContainer<?> rustfsContainer() {
		return new GenericContainer<>(DockerImageName.parse("rustfs/rustfs:1.0.1"))
				.withEnv("RUSTFS_ACCESS_KEY", "lftall")
				.withEnv("RUSTFS_SECRET_KEY", "lftall-local-secret")
				.withExposedPorts(9000);
	}

	// application.yaml 의 저장소 주소(localhost:9000) 대신 테스트 컨테이너 주소
	@Bean
	DynamicPropertyRegistrar storageProperties(GenericContainer<?> rustfsContainer) {
		return registry -> {
			String endpoint = "http://" + rustfsContainer.getHost() + ":" + rustfsContainer.getMappedPort(9000);
			registry.add("lftall.storage.endpoint", () -> endpoint);
			registry.add("lftall.storage.public-base-url", () -> endpoint + "/lftall-public");
			registry.add("lftall.storage.create-buckets", () -> "true");
		};
	}

	// application.yaml 의 Flyway 주소(5432) 대신 테스트 DB 를 쓰게 함
	@Bean
	DynamicPropertyRegistrar flywayProperties(PostgreSQLContainer postgres) {
		return registry -> {
			registry.add("spring.flyway.url", postgres::getJdbcUrl);
			registry.add("spring.flyway.user", postgres::getUsername);
			registry.add("spring.flyway.password", postgres::getPassword);
		};
	}

	// PC 의 .env 에 진짜 봇 토큰 · 첫 SUPER 값이 있어도 테스트는 가짜 디스코드 · 가짜 메일 · 관리자 없음으로 시작. 발송 · 공지 예약 작업은 테스트가 직접 부름
	@Bean
	DynamicPropertyRegistrar deliveryProperties() {
		return registry -> {
			registry.add("lftall.discord.bot-token", () -> "");
			registry.add("lftall.discord.home-guild-id", () -> "100000000000000777");
			registry.add("lftall.mail.enabled", () -> "false");
			registry.add("lftall.jobs.delivery-delay", () -> "1d");
			registry.add("lftall.jobs.notice-interval", () -> "1d");
			registry.add("lftall.admin.bootstrap.email", () -> "");
			registry.add("lftall.auth.email-code", () -> "false"); // 가입 코드는 EmailVerifyFlowTest 만 켜고 확인
		};
	}

}
