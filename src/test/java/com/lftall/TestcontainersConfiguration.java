package com.lftall;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.flywaydb.core.Flyway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.lftall.character.CharacterSource;
import com.lftall.character.CharacterSource.Fetched;

import io.github.vloeiolzlr.testcontainers.rustfs.RustFSContainer;

/**
 * 테스트용 DB · 파일 저장소.
 * 컨테이너는 테스트 실행 전체에서 Postgres · RustFS 한 쌍만 띄움 (처음 쓸 때 켜고, 끝나면 Testcontainers 가 정리).
 * 스프링 컨텍스트(설정이 다른 테스트 묶음)마다 새 DB 와 새 버킷 두 개를 만들어 씀 → 묶음끼리 데이터가 안 섞이는 건 예전과 같음.
 * 새 DB 는 처음에 한 번 Flyway 를 끝낸 틀(lftall_template)을 복사해서 만듦 → 묶음마다 V 파일 50여 개를 다시 돌리지 않음
 * (앱의 Flyway 는 그대로 켜져 있고, 할 일이 없음을 확인만 함).
 * 예전엔 묶음마다 컨테이너를 새로 띄워서 전체 실행 중 컨테이너가 60개 가까이 떠 있었음 (#221)
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	// 묶음마다 Hikari 풀(최대 10)이 살아 있어서 연결 수를 넉넉히
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:18"))
		.withCommand("postgres", "-c", "max_connections=500");

	// 파일 저장소 (compose.yaml 과 같은 RustFS). 포트 · 준비 대기 · 아이디 환경 변수는 라이브러리가 맡음 (#130)
	static final RustFSContainer RUSTFS = new RustFSContainer("rustfs/rustfs:1.0.1");

	private static final String TEMPLATE = "lftall_template";

	static {
		Startables.deepStart(POSTGRES, RUSTFS).join();
		sql("CREATE DATABASE " + TEMPLATE);
		Flyway.configure().dataSource(url(TEMPLATE), POSTGRES.getUsername(), POSTGRES.getPassword()).load().migrate();
	}

	private static final AtomicInteger CONTEXTS = new AtomicInteger();

	/** 이 컨텍스트만 쓰는 DB · 버킷 이름 (ctx1, ctx2 …). 컨텍스트마다 이 설정 클래스가 한 번씩 읽힘 */
	@Bean
	TestStore testStore() {
		String name = "ctx" + CONTEXTS.incrementAndGet();
		sql("CREATE DATABASE " + name + " TEMPLATE " + TEMPLATE);
		return new TestStore(url(name), "lftall-public-" + name, "lftall-private-" + name);
	}

	/** 컨테이너 기본 DB 에 붙어서 한 문장 실행 (DB 만들기) */
	private static void sql(String statement) {
		try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()); Statement st = c.createStatement()) {
			st.execute(statement);
		}
		catch (SQLException e) {
			throw new IllegalStateException("테스트 DB 준비 실패: " + statement, e);
		}
	}

	/** 같은 컨테이너의 다른 DB 주소 */
	private static String url(String database) {
		return POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1");
	}

	record TestStore(String jdbcUrl, String publicBucket, String privateBucket) {
	}

	// application.yaml 의 앱 DB(6432) · Flyway(5432) 주소 대신 이 컨텍스트의 테스트 DB
	@Bean
	DynamicPropertyRegistrar databaseProperties(TestStore store) {
		return registry -> {
			registry.add("spring.datasource.url", store::jdbcUrl);
			registry.add("spring.datasource.username", POSTGRES::getUsername);
			registry.add("spring.datasource.password", POSTGRES::getPassword);
			registry.add("spring.flyway.url", store::jdbcUrl);
			registry.add("spring.flyway.user", POSTGRES::getUsername);
			registry.add("spring.flyway.password", POSTGRES::getPassword);
		};
	}

	// application.yaml 의 저장소 주소 · 키(localhost:9000, lftall) · 버킷 대신 테스트 컨테이너 값
	@Bean
	DynamicPropertyRegistrar storageProperties(TestStore store) {
		return registry -> {
			registry.add("lftall.storage.endpoint", RUSTFS::getS3Url);
			registry.add("lftall.storage.access-key", RUSTFS::getAccessKey);
			registry.add("lftall.storage.secret-key", RUSTFS::getSecretKey);
			registry.add("lftall.storage.public-bucket", store::publicBucket);
			registry.add("lftall.storage.private-bucket", store::privateBucket);
			registry.add("lftall.storage.public-base-url", () -> RUSTFS.getS3Url() + "/" + store.publicBucket());
			registry.add("lftall.storage.create-buckets", () -> "true");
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
