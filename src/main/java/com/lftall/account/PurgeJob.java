package com.lftall.account;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 탈퇴 30일 지난 회원 개인정보 삭제 — 매일 04:00 UTC (lftall.jobs.purge-cron), 서버가 여러 대여도 한 대만 (6-9, #53) */
@Component
public class PurgeJob {

	private static final Logger log = LoggerFactory.getLogger(PurgeJob.class);

	private final PurgeService purges;

	public PurgeJob(PurgeService purges) {
		this.purges = purges;
	}

	@Scheduled(cron = "${lftall.jobs.purge-cron:0 0 4 * * *}", zone = "UTC")
	@SchedulerLock(name = "member-purge", lockAtMostFor = "PT30M")
	public void run() {
		int purged = purges.purgeDue();
		if (purged > 0) {
			log.info("탈퇴 30일이 지난 회원 {}명의 개인정보를 지웠습니다", purged);
		}
	}

}
