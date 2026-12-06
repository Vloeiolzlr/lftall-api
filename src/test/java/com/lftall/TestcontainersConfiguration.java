package com.lftall;

import java.util.List;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.lftall.character.CharacterSource;
import com.lftall.character.CharacterSource.Fetched;

import io.github.vloeiolzlr.testcontainers.rustfs.RustFSContainer;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
	}

	// 파일 저장소 (compose.yaml 과 같은 RustFS). 포트 · 준비 대기 · 아이디 환경 변수는 라이브러리가 맡음 (#130)
	@Bean
	RustFSContainer rustfsContainer() {
		return new RustFSContainer("rustfs/rustfs:1.0.1");
	}

	// application.yaml 의 저장소 주소 · 키(localhost:9000, lftall) 대신 테스트 컨테이너 값
	@Bean
	DynamicPropertyRegistrar storageProperties(RustFSContainer rustfs) {
		return registry -> {
			registry.add("lftall.storage.endpoint", rustfs::getS3Url);
			registry.add("lftall.storage.access-key", rustfs::getAccessKey);
			registry.add("lftall.storage.secret-key", rustfs::getSecretKey);
			registry.add("lftall.storage.public-base-url", () -> rustfs.getS3Url() + "/lftall-public");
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
			registry.add("lftall.jobs.character-sync-on-start", () -> "false"); // 캐릭터 자동 갱신은 테스트가 직접 부름 (#163)
		};
	}

	// 캐릭터 목록 (#163) — 진짜 Riot · 블리자드 · valorant-api 대신 고정 목록 (인터넷 없이, 늘 같은 결과)
	@Bean
	@Primary
	CharacterSource fakeCharacters() {
		return game -> switch (game) {
			case OW2 -> List.of(new Fetched("kiriko", "키리코", "Kiriko"), new Fetched("ana", "아나", "Ana"),
					new Fetched("dva", "D.Va", "D.Va"), new Fetched("soldier-76", "솔저: 76", "Soldier: 76"));
			case VAL -> List.of(new Fetched("jett", "제트", "Jett"), new Fetched("kay-o", "케이/오", "KAY/O"));
			case LOL -> List.of(new Fetched("ahri", "아리", "Ahri"), new Fetched("monkeyking", "오공", "Wukong"));
		};
	}

}
