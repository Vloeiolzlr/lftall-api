package com.lftall.war;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 클랜대전 예약 작업 — 기본 5분마다 (lftall.jobs.war-interval)
 * - 답할 시간(48시간 또는 경기 시각)이 지난 받은 신청 → CANCELED
 * - 한쪽만 결과를 넣고 48시간이 지난 대전 → 그 결과로 확정 (대전마다 따로 트랜잭션)
 */
@Component
public class WarJob {

	private static final Logger log = LoggerFactory.getLogger(WarJob.class);

	private final WarRepository wars;
	private final WarService service;

	public WarJob(WarRepository wars, WarService service) {
		this.wars = wars;
		this.service = service;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.war-interval:PT5M}")
	@SchedulerLock(name = "clan-war", lockAtMostFor = "PT4M")
	public void run() {
		int expired = wars.expireProposals();
		if (expired > 0) {
			log.info("답이 없는 클랜대전 신청 {}건을 취소했습니다", expired);
		}
		int confirmed = 0;
		for (UUID id : wars.dueConfirms()) {
			try {
				if (service.autoConfirm(id)) {
					confirmed++;
				}
			}
			catch (RuntimeException e) {
				log.warn("클랜대전 {} 자동 확정 실패", id, e);
			}
		}
		if (confirmed > 0) {
			log.info("한쪽만 입력한 클랜대전 {}건을 48시간 뒤 확정했습니다", confirmed);
		}
	}

}
