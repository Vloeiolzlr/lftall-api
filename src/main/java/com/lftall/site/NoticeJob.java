package com.lftall.site;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 공지 예약 작업 (2026-10-13 결정, #49) — 1분마다 (lftall.jobs.notice-interval).
 * 예약 공지는 시작 시각에 게시 (+ sendNow 로 기다리던 알림을 큐에), 게시 중 공지는 끝 시각에 종료 (상단 띠도 해제)
 */
@Component
public class NoticeJob {

	private static final Logger log = LoggerFactory.getLogger(NoticeJob.class);

	private final NoticeService notices;

	public NoticeJob(NoticeService notices) {
		this.notices = notices;
	}

	@Scheduled(fixedDelayString = "${lftall.jobs.notice-interval:1m}", initialDelayString = "${lftall.jobs.notice-interval:1m}")
	@SchedulerLock(name = "notice-schedule", lockAtMostFor = "PT50S")
	public void run() {
		int[] done = notices.tick();
		if (done[0] > 0 || done[1] > 0) {
			log.info("예약 공지 {}건을 게시하고, 끝난 공지 {}건을 내렸습니다", done[0], done[1]);
		}
	}

}
