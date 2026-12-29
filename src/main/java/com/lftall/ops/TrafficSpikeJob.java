package com.lftall.ops;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.common.security.SecurityAlerter;
import com.lftall.common.security.SecurityAlerter.Level;

/**
 * 요청 급증 알림 (#235, 2026-12-29 결정). 10분마다 이 서버가 받은 요청 수를 보고,
 * 지난 하루(DB traffic_hourly) 10분 평균의 5배 이상이면서 1000건 이상이면 #보안-알림.
 * 켜진 뒤 첫 10분은 비교할 값이 없어서 건너뜀. 서버마다 자기 메모리라 잠금 없이 각자 (배포 중 잠깐 두 대)
 */
@Component
public class TrafficSpikeJob {

	static final int TIMES = 5;

	private final TrafficCounter counter;
	private final TrafficRepository traffic;
	private final SecurityAlerter alerts;
	private final long minRequests;
	private long[] last;

	public TrafficSpikeJob(TrafficCounter counter, TrafficRepository traffic, SecurityAlerter alerts,
			@Value("${lftall.ops.spike-min-requests:1000}") long minRequests) {
		this.counter = counter;
		this.traffic = traffic;
		this.alerts = alerts;
		this.minRequests = minRequests;
	}

	@Scheduled(cron = "${lftall.jobs.traffic-spike-cron:0 */10 * * * *}", zone = "UTC")
	public void run() {
		check(Instant.now());
	}

	/** 지난 check 이후 요청 수를 평소와 비교. 알림을 보냈으면 true (테스트용) */
	public synchronized boolean check(Instant now) {
		long[] t = counter.totals();
		long[] prev = last;
		last = t;
		if (prev == null) {
			return false;
		}
		long requests = t[0] - prev[0];
		long clientErrors = t[1] - prev[1];
		if (requests < minRequests) {
			return false;
		}
		Instant to = now.truncatedTo(ChronoUnit.HOURS);
		long day = 0;
		for (TrafficRepository.Hour h : traffic.hours(to.minus(Duration.ofDays(1)))) {
			if (h.hourAt().isBefore(to)) {
				day += h.requests();
			}
		}
		long avg = day / 144; // 하루 = 10분 × 144
		if (requests < avg * TIMES) {
			return false;
		}
		String times = avg == 0 ? "평소 기록 없음" : "평소 " + avg + "건의 " + (requests / avg) + "배";
		alerts.alert(Level.MEDIUM, "SPIKE", "요청 급증", "10분 동안 요청 " + requests + "건 (" + times + ")",
				"그중 4xx (없는 주소 · 막힘 등): " + clientErrors + "건\n관리자 서버 상태 화면에서 어떤 API 인지 볼 수 있어요");
		return true;
	}

}
