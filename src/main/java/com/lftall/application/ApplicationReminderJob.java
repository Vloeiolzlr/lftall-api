package com.lftall.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 검토 안 한 지원 알림 (#181, 2026-12-09 결정): 매일 10:00 KST, 7일 넘게 「검토 중」인 지원이 있는 공고마다
 * 구단에 알림 한 번 (사이트 + 구단 스위치대로 DM · 이메일). 선수에게는 안 보냄. 마감 · 숨김 · 대신 올린 공고는 뺌
 */
@Component
public class ApplicationReminderJob {

	private static final Logger log = LoggerFactory.getLogger(ApplicationReminderJob.class);

	private final ApplicationService applications;

	public ApplicationReminderJob(ApplicationService applications) {
		this.applications = applications;
	}

	@Scheduled(cron = "${lftall.jobs.application-remind-cron:0 0 1 * * *}", zone = "UTC")
	@SchedulerLock(name = "application-remind", lockAtMostFor = "PT10M")
	public void run() {
		int postings = applications.remindWaiting();
		if (postings > 0) {
			log.info("검토 안 한 지원 알림: 공고 {}개", postings);
		}
	}

}
