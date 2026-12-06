package com.lftall.common.scheduling;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.lftall.common.error.ErrorAlerter;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;

/**
 * 예약 작업(@Scheduled) 켜기 + ShedLock.
 * 서버가 여러 대여도 같은 작업은 한 대에서만 돎 — 잠금은 V1 의 shedlock 표 (시각은 DB 시계 UTC 기준).
 * defaultLockAtMostFor: 작업 중 서버가 죽어도 이 시간이 지나면 잠금이 풀림
 * 작업이 예외로 끝나면 로그 + #api-에러 디스코드 채널 (#158). 작업은 다음 차례에 그대로 다시 돎
 */
@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class SchedulingConfig {

	private static final Logger log = LoggerFactory.getLogger(SchedulingConfig.class);

	@Bean
	ThreadPoolTaskSchedulerCustomizer jobErrorAlert(ErrorAlerter alerter) {
		return scheduler -> scheduler.setErrorHandler(e -> {
			log.error("예약 작업 실패", e);
			alerter.api(e, "예약 작업", null, null);
		});
	}

	@Bean
	LockProvider lockProvider(DataSource dataSource) {
		return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
				.withJdbcTemplate(new JdbcTemplate(dataSource))
				.usingDbTime()
				.build());
	}

}
