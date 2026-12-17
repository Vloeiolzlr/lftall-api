plugins {
	java
	id("org.springframework.boot") version "4.1.1"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "com.lftall"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
	// 직접 만든 테스트 라이브러리 testcontainers-rustfs (#130). JitPack 에서는 이것만 받게 제한
	maven("https://jitpack.io") {
		content { includeGroup("com.github.Vloeiolzlr") }
	}
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-mail") // 알림 이메일 (SMTP)
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation(platform("software.amazon.awssdk:bom:2.39.6")) // AWS SDK v2 버전 묶음
	implementation("software.amazon.awssdk:s3") // S3 호환 저장소 (RustFS · AWS S3 · R2)
	implementation("software.amazon.awssdk:lightsail") // 서버 상태 페이지: Lightsail 월 전송량 읽기 (#183)
	implementation("net.javacrumbs.shedlock:shedlock-spring:7.10.1") // 예약 작업이 서버 여러 대에서 한 번만 돌게
	implementation("net.javacrumbs.shedlock:shedlock-provider-jdbc-template:7.10.1") // 잠금은 V1 의 shedlock 표에
	implementation("org.jsoup:jsoup:1.21.2") // 글 편집기 HTML 에서 허용한 태그만 남기기 (#136)
	implementation("com.anthropic:anthropic-java:3.22.0") // AI 번역 (#199) — Claude Haiku 5.5
	runtimeOnly("org.postgresql:postgresql")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-client-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation("com.github.Vloeiolzlr:testcontainers-rustfs:v0.1.0") // 테스트용 파일 저장소 (RustFS)
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
}

// DB · 컨테이너 없이 도는 단위 테스트만 (com.lftall 아래 하위 패키지, mock 사용). 규칙만 고쳤을 때 몇 초 안에 확인 (#221)
// 통합 테스트(*FlowTest 등, com.lftall 바로 아래)까지 전부는 ./gradlew test
tasks.register<Test>("unitTest") {
	description = "DB 없이 도는 단위 테스트만"
	group = "verification"
	testClassesDirs = sourceSets["test"].output.classesDirs
	classpath = sourceSets["test"].runtimeClasspath
	exclude("com/lftall/*.class")
}
