package com.lftall.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * DM · 이메일 발송 예약 작업 — 10초마다 (lftall.jobs.delivery-delay).
 * 서버가 여러 대여도 줄마다 한 대만 가져가서 (SKIP LOCKED) ShedLock 없이 모두 돌아도 됨
 */
@Component
public class DeliveryJob {

	private static final Logger log = LoggerFactory.getLogger(DeliveryJob.class);

	private final DeliveryService deliveries;

	public DeliveryJob(DeliveryService deliveries) {
		this.deliveries = deliveries;
	}

	@Scheduled(fixedDelayString = "${lftall.jobs.delivery-delay:10s}", initialDelayString = "${lftall.jobs.delivery-delay:10s}")
	public void run() {
		try {
			int n = deliveries.sendDue();
			if (n > 0) {
				log.debug("DM · 이메일 {}건 처리", n);
			}
		}
		catch (RuntimeException e) { // DB 가 잠깐 안 될 때 등 — 다음 차례에 다시
			log.warn("DM · 이메일 발송 작업 실패: {}", e.getMessage());
		}
	}

}
