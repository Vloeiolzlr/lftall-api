package com.lftall.site;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 지난 날 방문자 무작위 값 · 400일 지난 방문 기록 삭제 — 매일 15:10 UTC (한국 00:10), 서버가 여러 대여도 한 대만 (#98) */
@Component
public class VisitPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(VisitPurgeJob.class);

	private final VisitService visits;

	public VisitPurgeJob(VisitService visits) {
		this.visits = visits;
	}

	@Scheduled(cron = "${lftall.jobs.visit-purge-cron:0 10 15 * * *}", zone = "UTC")
	@SchedulerLock(name = "visit-purge", lockAtMostFor = "PT30M")
	public void run() {
		int[] n = visits.purge();
		if (n[0] + n[1] > 0) {
			log.info("방문자 무작위 값 {}개 · 오래된 방문 기록 {}줄을 지웠습니다", n[0], n[1]);
		}
	}

}
