package com.lftall.site;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 매일 15:10 UTC (한국 00:10), 서버가 여러 대여도 한 대만.
 * - 지난 날 방문자 무작위 값 · 400일 지난 방문 기록 삭제 (#98)
 * - 지난 달 순 방문자 · 재방문 · 세션 시간 숫자 저장 (#189, 원본 지우기 전에)
 * - 30일 동안 안 쓴 관리자 IP 삭제 (#195)
 * - 90일 지난 방문 흐름 원본 → 날짜별 화면 합계로 옮기고 삭제 (#173)
 */
@Component
public class VisitPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(VisitPurgeJob.class);

	private final VisitService visits;
	private final VisitFlowService flow;
	private final AdminIps adminIps;

	public VisitPurgeJob(VisitService visits, VisitFlowService flow, AdminIps adminIps) {
		this.visits = visits;
		this.flow = flow;
		this.adminIps = adminIps;
	}

	@Scheduled(cron = "${lftall.jobs.visit-purge-cron:0 10 15 * * *}", zone = "UTC")
	@SchedulerLock(name = "visit-purge", lockAtMostFor = "PT30M")
	public void run() {
		int[] n = visits.purge();
		if (n[0] + n[1] > 0) {
			log.info("방문자 무작위 값 {}개 · 오래된 방문 기록 {}줄을 지웠습니다", n[0], n[1]);
		}
		int ips = adminIps.purge();
		if (ips > 0) {
			log.info("30일 동안 안 쓴 관리자 IP {}개를 지웠습니다", ips);
		}
		if (flow.saveLastMonth()) {
			log.info("지난 달 방문 숫자를 저장했습니다");
		}
		int[] r = flow.rollup();
		if (r[1] > 0) {
			log.info("방문 흐름 원본 {}줄을 합계 {}줄로 옮기고 지웠습니다", r[1], r[0]);
		}
	}

}
