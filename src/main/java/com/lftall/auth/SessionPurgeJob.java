package com.lftall.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 만료된 로그인 세션 · 하루 지난 이메일 인증 코드 · 지난 소셜 가입 대기(#154) 줄 삭제 — 매일 03:30 UTC (lftall.jobs.session-purge-cron), 서버가 여러 대여도 한 대만 (7-14, #76) */
@Component
public class SessionPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(SessionPurgeJob.class);

	private final SessionService sessions;
	private final EmailCodeService codes;
	private final OAuthSignupService oauthSignups;

	public SessionPurgeJob(SessionService sessions, EmailCodeService codes, OAuthSignupService oauthSignups) {
		this.sessions = sessions;
		this.codes = codes;
		this.oauthSignups = oauthSignups;
	}

	@Scheduled(cron = "${lftall.jobs.session-purge-cron:0 30 3 * * *}", zone = "UTC")
	@SchedulerLock(name = "session-purge", lockAtMostFor = "PT30M")
	public void run() {
		int purged = sessions.purgeExpired();
		if (purged > 0) {
			log.info("만료된 세션 {}개를 지웠습니다", purged);
		}
		codes.purgeOld(); // 하루 지난 이메일 인증 코드 (#104)
		oauthSignups.purgeExpired(); // 30분 지난 소셜 가입 대기 (#154)
	}

}
