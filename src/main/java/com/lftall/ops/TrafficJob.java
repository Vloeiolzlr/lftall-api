package com.lftall.ops;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.ops.TrafficCounter.HourRow;

import jakarta.annotation.PreDestroy;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 요청 수 저장 · 정리 (#183).
 * - 매시 1분: 지난 시간 숫자를 DB 에 더함 (서버마다 자기 메모리라 잠금 없이 각자)
 * - 꺼질 때 (배포): 지금 시간 숫자까지 DB 에 더함 → 배포해도 안 사라짐
 * - 매일 03:40 UTC: 30일 지난 요청 기록 삭제 (한 대만)
 */
@Component
public class TrafficJob {

	private static final Logger log = LoggerFactory.getLogger(TrafficJob.class);
	static final Duration KEEP = Duration.ofDays(30);

	private final TrafficCounter counter;
	private final TrafficRepository traffic;

	public TrafficJob(TrafficCounter counter, TrafficRepository traffic) {
		this.counter = counter;
		this.traffic = traffic;
	}

	@Scheduled(cron = "${lftall.jobs.traffic-flush-cron:0 1 * * * *}", zone = "UTC")
	public void flush() {
		save(counter.drain(Instant.now().truncatedTo(ChronoUnit.HOURS)));
	}

	@PreDestroy
	public void flushAll() {
		try {
			save(counter.drain(null));
		} catch (RuntimeException e) {
			log.warn("꺼지면서 요청 수를 저장하지 못했습니다", e);
		}
	}

	@Scheduled(cron = "${lftall.jobs.traffic-purge-cron:0 40 3 * * *}", zone = "UTC")
	@SchedulerLock(name = "traffic-purge", lockAtMostFor = "PT10M")
	public void purge() {
		int n = traffic.purge(Instant.now().minus(KEEP));
		if (n > 0) {
			log.info("30일 지난 요청 기록 {}줄을 지웠습니다", n);
		}
	}

	private void save(List<HourRow> rows) {
		if (!rows.isEmpty()) {
			traffic.add(rows);
		}
	}

}
