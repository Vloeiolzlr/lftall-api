package com.lftall.clan;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;


import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import com.lftall.inbox.RequestEvents;

/**
 * 클랜 가입 신청 자동 마감: 48시간(expires_at) 동안 답이 없는 PENDING → CLOSED. 기본 5분마다 (lftall.jobs.join-expire-interval).
 * 읽을 때도 expires_at 으로 대기 중이 아닌 것으로 보므로, 이 작업은 DB 값을 맞춰 두는 정리용 (신청함 · 알림 단계가 DB 값을 봄).
 * 마감된 신청은 신청자에게 마감 알림 (#33)
 */
@Component
public class JoinRequestExpireJob {

	private static final Logger log = LoggerFactory.getLogger(JoinRequestExpireJob.class);

	private final JoinRequestRepository joins;
	private final ApplicationEventPublisher events;

	public JoinRequestExpireJob(JoinRequestRepository joins, ApplicationEventPublisher events) {
		this.joins = joins;
		this.events = events;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.join-expire-interval:PT5M}")
	@SchedulerLock(name = "clan-join-expire", lockAtMostFor = "PT4M")
	public void run() {
		List<UUID> closed = joins.closeExpired();
		events.publishEvent(new RequestEvents.Closed(closed, null));
		if (!closed.isEmpty()) {
			log.info("답이 없던 클랜 가입 신청 {}건을 마감했습니다", closed.size());
		}
	}

}
