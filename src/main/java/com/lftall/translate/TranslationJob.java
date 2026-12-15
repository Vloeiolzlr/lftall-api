package com.lftall.translate;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * AI 번역 줄을 몇 초마다 비움 (#199). 서버가 2대여도 ShedLock 으로 한쪽만.
 * 실패 · 월 상한 예외는 SchedulingConfig 가 #api-에러 로 알림. 키가 비면(로컬 · 테스트) 아무것도 안 함.
 */
@Component
public class TranslationJob {

	private final TranslationService translations;

	public TranslationJob(TranslationService translations) {
		this.translations = translations;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.translate-interval:PT15S}")
	@SchedulerLock(name = "translate", lockAtMostFor = "PT5M")
	public void run() {
		translations.runBatch();
	}

}
