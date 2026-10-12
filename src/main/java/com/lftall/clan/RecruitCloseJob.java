package com.lftall.clan;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 클랜원 모집 글 자동 마감: 마감일 자정(closes_at)이 지난 OPEN 글 → CLOSED. 기본 5분마다 (lftall.jobs.recruit-close-interval).
 * 읽을 때도 closes_at 으로 CLOSED 로 보이므로, 이 작업은 DB 값을 맞춰 두는 정리용. 대기 가입 신청은 그대로 (48시간 만료)
 */
@Component
public class RecruitCloseJob {

	private static final Logger log = LoggerFactory.getLogger(RecruitCloseJob.class);

	private final RecruitRepository recruits;

	public RecruitCloseJob(RecruitRepository recruits) {
		this.recruits = recruits;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.recruit-close-interval:PT5M}")
	@SchedulerLock(name = "recruit-close", lockAtMostFor = "PT4M")
	public void run() {
		int closed = recruits.closeExpired(null);
		if (closed > 0) {
			log.info("마감일이 지난 클랜원 모집 글 {}건을 마감했습니다", closed);
		}
	}

}
