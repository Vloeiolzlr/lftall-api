package com.lftall.common.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 운영(prod) 프로필로 켤 때 꼭 필요한 환경 변수가 다 있는지 먼저 확인 (8-1).
 * 하나라도 비었으면 DB 연결 · 빈 만들기 전에 이름을 모두 적어서 시작 실패.
 * 설정 파일을 다 읽은 뒤(환경 준비 끝) 한 번 돎 — 등록은 META-INF/spring.factories.
 * 값은 로그에 찍지 않음 (이름만).
 */
public class ProdSettingsCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

	/** application-prod.yaml 에서 기본값 없이 ${…} 로 쓰는 것 (목록: deploy/prod-env.example) */
	static final List<String> REQUIRED = List.of(
			"DB_URL", "FLYWAY_URL", "DB_USERNAME", "DB_PASSWORD",
			"GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET", "DISCORD_CLIENT_ID", "DISCORD_CLIENT_SECRET",
			"DISCORD_BOT_TOKEN", "DISCORD_HOME_GUILD_ID",
			"MAIL_HOST", "MAIL_USERNAME", "MAIL_PASSWORD",
			"OAUTH_COOKIE_SECRET", "ADMIN_TOTP_KEY", "WEB_PROXY_KEY",
			"STORAGE_ENDPOINT", "STORAGE_ACCESS_KEY", "STORAGE_SECRET_KEY", "STORAGE_PUBLIC_BASE_URL");

	/** 비밀 키 최소 길이 (openssl rand -base64 48 → 64글자) */
	static final int MIN_SECRET_LENGTH = 32;

	@Override
	public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
		ConfigurableEnvironment env = event.getEnvironment();
		if (!env.acceptsProfiles(Profiles.of("prod"))) {
			return;
		}
		List<String> problems = problems(env);
		if (!problems.isEmpty()) {
			throw new IllegalStateException("운영(prod) 설정이 덜 됐어요 — " + String.join(" · ", problems));
		}
	}

	/** 문제 목록 (없으면 빈 목록). 테스트에서도 씀 */
	static List<String> problems(Environment env) {
		List<String> problems = new ArrayList<>();
		List<String> missing = REQUIRED.stream().filter(name -> blank(env.getProperty(name))).toList();
		if (!missing.isEmpty()) {
			problems.add("빈 환경 변수: " + String.join(", ", missing));
		}
		for (String name : List.of("OAUTH_COOKIE_SECRET", "ADMIN_TOTP_KEY", "WEB_PROXY_KEY")) {
			String v = env.getProperty(name);
			if (!blank(v) && (v.trim().length() < MIN_SECRET_LENGTH || v.trim().equals("lftall-local-totp-key"))) {
				problems.add(name + " 는 " + MIN_SECRET_LENGTH + "글자 이상 임의 값 (openssl rand -base64 48)");
			}
		}
		// 기본값이 있는 주소도 https 인지 (쿠키가 Secure 라 http 면 로그인이 안 됨)
		for (String key : List.of("lftall.web-url", "lftall.api-url")) {
			String v = env.getProperty(key);
			if (blank(v) || !v.startsWith("https://")) {
				problems.add(key + " 는 https:// 로 시작해야 함");
			}
		}
		// 이메일 가입 인증은 운영에서 끌 수 없음 (#104)
		if (!"true".equalsIgnoreCase(String.valueOf(env.getProperty("lftall.auth.email-code", "true")).trim())) {
			problems.add("lftall.auth.email-code 는 운영에서 true 여야 함");
		}
		String publicBase = env.getProperty("STORAGE_PUBLIC_BASE_URL");
		if (!blank(publicBase) && !publicBase.startsWith("https://")) {
			problems.add("STORAGE_PUBLIC_BASE_URL 는 https:// 로 시작해야 함");
		}
		return problems;
	}

	private static boolean blank(String v) {
		return v == null || v.isBlank();
	}

}
