package com.lftall.posting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 공고 자동 마감: 마감일 자정(closes_at)이 지난 OPEN 공고 → CLOSED. 기본 5분마다 (lftall.jobs.posting-close-interval).
 * 읽을 때도 closes_at 으로 CLOSED 로 보이므로, 이 작업은 DB 값을 맞춰 두는 정리용 (다음 단계 알림 · 통계가 DB 값을 봄)
 */
@Component
public class PostingCloseJob {

	private static final Logger log = LoggerFactory.getLogger(PostingCloseJob.class);

	private final PostingRepository postings;

	public PostingCloseJob(PostingRepository postings) {
		this.postings = postings;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.posting-close-interval:PT5M}")
	@SchedulerLock(name = "posting-close", lockAtMostFor = "PT4M")
	public void run() {
		int closed = postings.closeExpired();
		if (closed > 0) {
			log.info("마감일이 지난 공고 {}건을 마감했습니다", closed);
		}
	}

}
