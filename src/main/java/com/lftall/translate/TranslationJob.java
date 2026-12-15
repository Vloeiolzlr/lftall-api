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
	private final TranslationRepository repo;

	public TranslationJob(TranslationService translations, TranslationRepository repo) {
		this.translations = translations;
		this.repo = repo;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.translate-interval:PT15S}")
	@SchedulerLock(name = "translate", lockAtMostFor = "PT5M")
	public void run() {
		translations.runBatch();
	}

	/**
	 * 6시간마다: 원글이 없어진 번역본 지우기 + 번역본이 없는 대상 줄에 넣기.
	 * 배포 3분 뒤 첫 차례에 기존 선수 프로필이 전부 줄에 들어감 (5개씩 15초마다 → 수십 개면 몇 분)
	 */
	@Scheduled(initialDelayString = "PT3M", fixedDelayString = "${lftall.jobs.translate-sweep-interval:PT6H}")
	@SchedulerLock(name = "translate-sweep", lockAtMostFor = "PT10M")
	public void sweep() {
		if (!translations.enabled()) {
			return;
		}
		repo.deleteOrphans();
		repo.enqueueMissing();
	}

}
