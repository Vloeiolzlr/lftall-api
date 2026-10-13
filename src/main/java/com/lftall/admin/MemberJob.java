package com.lftall.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 기간이 끝난 정지 회원 → 활동 중으로 (기본 5분마다, lftall.jobs.member-interval). 이력 · 알림은 MemberService (#45) */
@Component
public class MemberJob {

	private static final Logger log = LoggerFactory.getLogger(MemberJob.class);

	private final MemberService members;

	public MemberJob(MemberService members) {
		this.members = members;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.member-interval:PT5M}")
	@SchedulerLock(name = "member-release", lockAtMostFor = "PT4M")
	public void run() {
		int released = members.releaseExpired();
		if (released > 0) {
			log.info("정지 기간이 끝난 회원 {}명을 풀었습니다", released);
		}
	}

}
