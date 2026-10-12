package com.lftall.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 첫 SUPER 계정 (2026-10-12 결정, #37). .env 의 ADMIN_BOOTSTRAP_EMAIL · PASSWORD · NAME 이 있고
 * 관리자가 한 명도 없을 때만 서버가 켜지면서 만듦. 그 이메일로 선수 · 구단 가입이 이미 돼 있으면 만들지 않음 (경고만).
 * 2단계 인증은 첫 로그인 때 등록. 다음 관리자부터는 초대 (6-8).
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

	public enum Result { CREATED, SKIPPED_NO_CONFIG, SKIPPED_ADMIN_EXISTS, SKIPPED_EMAIL_TAKEN, SKIPPED_INVALID_EMAIL, SKIPPED_WEAK_PASSWORD }

	private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

	private final AdminRepository admins;
	private final JdbcTemplate jdbc;
	private final PasswordEncoder encoder;
	private final TransactionTemplate tx;
	private final String email;
	private final String password;
	private final String name;

	public AdminBootstrap(AdminRepository admins, JdbcTemplate jdbc, PasswordEncoder encoder, TransactionTemplate tx,
			@Value("${lftall.admin.bootstrap.email:}") String email,
			@Value("${lftall.admin.bootstrap.password:}") String password,
			@Value("${lftall.admin.bootstrap.name:}") String name) {
		this.admins = admins;
		this.jdbc = jdbc;
		this.encoder = encoder;
		this.tx = tx;
		this.email = email;
		this.password = password;
		this.name = name;
	}

	@Override
	public void run(ApplicationArguments args) {
		Result r = createFirstSuper(email, password, name);
		switch (r) {
			case CREATED -> log.info("첫 최고관리자 계정을 만들었습니다: {} — 첫 로그인 때 2단계 인증을 등록하세요", email.trim());
			case SKIPPED_EMAIL_TAKEN -> log.warn("ADMIN_BOOTSTRAP_EMAIL({}) 은 이미 가입된 이메일이라 관리자를 만들지 않았습니다", email.trim());
			case SKIPPED_INVALID_EMAIL -> log.warn("ADMIN_BOOTSTRAP_EMAIL({}) 이 이메일 형식이 아니라 관리자를 만들지 않았습니다", email.trim());
			case SKIPPED_WEAK_PASSWORD -> log.warn("ADMIN_BOOTSTRAP_PASSWORD 는 8자 이상이어야 합니다 — 관리자를 만들지 않았습니다");
			default -> {
			}
		}
	}

	/** 관리자가 없을 때만 SUPER 하나 (테스트도 이걸 부름) */
	public Result createFirstSuper(String email, String password, String name) {
		if (email == null || email.isBlank() || password == null || password.isBlank()) {
			return Result.SKIPPED_NO_CONFIG;
		}
		if (!email.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
			return Result.SKIPPED_INVALID_EMAIL;
		}
		if (password.length() < 8 || password.length() > 72) {
			return Result.SKIPPED_WEAK_PASSWORD;
		}
		String mail = email.trim();
		String display = (name == null || name.isBlank()) ? "관리자" : name.trim();
		return tx.execute(s -> {
			jdbc.execute("LOCK TABLE admin_accounts IN EXCLUSIVE MODE"); // 서버 여러 대가 동시에 켜져도 하나만
			if (admins.any()) {
				return Result.SKIPPED_ADMIN_EXISTS;
			}
			if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM users WHERE email = ?)",
					Boolean.class, mail))) {
				return Result.SKIPPED_EMAIL_TAKEN;
			}
			admins.insertSuper(mail, encoder.encode(password), display);
			return Result.CREATED;
		});
	}

}
