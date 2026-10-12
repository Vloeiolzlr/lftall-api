package com.lftall.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 월별 파티션 예약 작업 — 매일 03:00 UTC 한 번 (lftall.jobs.partition-cron), 서버가 여러 대여도 한 대만 (ShedLock)
 * - 알림 · 처리 기록: 이번 달 + 다음 3달 파티션이 없으면 만듦 (V1 ensure_monthly_partitions · V6 ensure_audit_partitions)
 * - 알림: 90일이 지난 달 파티션은 통째로 지움 (V1 drop_old_partitions). 처리 기록은 지우지 않음
 * - DM · 이메일 발송 기록(V13)도 90일 지나면 지움
 */
@Component
public class PartitionJob {

	private static final Logger log = LoggerFactory.getLogger(PartitionJob.class);

	/** V5 에서 알림 파티션을 만들 때와 같은 저장 옵션 */
	private static final String NOTIFICATION_STORAGE =
			"fillfactor = 90, autovacuum_vacuum_scale_factor = 0.02, autovacuum_analyze_scale_factor = 0.01";

	private final JdbcTemplate jdbc;

	public PartitionJob(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Scheduled(cron = "${lftall.jobs.partition-cron:0 0 3 * * *}", zone = "UTC")
	@SchedulerLock(name = "partitions", lockAtMostFor = "PT30M")
	public void run() {
		Integer made = jdbc.queryForObject("SELECT ensure_monthly_partitions('notifications', 3, ?)", Integer.class,
				NOTIFICATION_STORAGE);
		Integer audit = jdbc.queryForObject("SELECT ensure_audit_partitions(3)", Integer.class);
		Integer dropped = jdbc.queryForObject("SELECT drop_old_partitions('notifications', interval '90 days')",
				Integer.class);
		int deliveries = jdbc.update("DELETE FROM notification_deliveries WHERE created_at < now() - interval '90 days'");
		log.info("파티션 정리: 알림 {}개 · 처리 기록 {}개 만듦, 오래된 알림 파티션 {}개 · 발송 기록 {}줄 지움", made, audit, dropped,
				deliveries);
	}

}
