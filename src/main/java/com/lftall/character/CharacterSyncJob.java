package com.lftall.character;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 캐릭터 목록 자동 갱신 (#163) — 매일 19:20 UTC (한국 04:20), 서버가 여러 대여도 한 대만.
 * 켤 때 어느 게임이든 목록이 비어 있으면 30초 뒤 한 번 더 (처음 배포 · 로컬).
 * 새 캐릭터만 추가하고, 관리자가 지운 건 되살리지 않음. 한 게임이 실패해도 나머지는 하고, 끝에 예외 → #api-에러 알림.
 * 끝나면 예전 자유 입력(picks)을 아직 안 옮긴 프로필을 옮김 (LegacyPicks)
 */
@Component
public class CharacterSyncJob {

	private static final Logger log = LoggerFactory.getLogger(CharacterSyncJob.class);

	private final CharacterSource source;
	private final CharacterRepository characters;
	private final LegacyPicks legacy;
	private final TaskScheduler scheduler;
	private final boolean syncOnStart;

	public CharacterSyncJob(CharacterSource source, CharacterRepository characters, LegacyPicks legacy,
			TaskScheduler scheduler, @Value("${lftall.jobs.character-sync-on-start:true}") boolean syncOnStart) {
		this.source = source;
		this.characters = characters;
		this.legacy = legacy;
		this.scheduler = scheduler;
		this.syncOnStart = syncOnStart;
	}

	@Scheduled(cron = "${lftall.jobs.character-sync-cron:0 20 19 * * *}", zone = "UTC")
	@SchedulerLock(name = "character-sync", lockAtMostFor = "PT10M")
	public void run() {
		sync();
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onStart() {
		boolean empty = false;
		for (Game g : Game.values()) {
			empty |= characters.countActive(g.name()) == 0;
		}
		if (syncOnStart && empty) {
			scheduler.schedule(this::sync, Instant.now().plusSeconds(30));
		}
	}

	/** 세 게임 모두 받아서 추가. 실패한 게임이 있으면 끝에 한꺼번에 예외 */
	public void sync() {
		List<String> failed = new ArrayList<>();
		RuntimeException first = null;
		for (Game g : Game.values()) {
			try {
				int added = 0;
				for (CharacterSource.Fetched f : source.fetch(g)) {
					if (characters.upsertAuto(g.name(), f.slug(), f.nameKo(), f.nameEn())) {
						added++;
					}
				}
				if (added > 0) {
					log.info("{} 캐릭터 {}개를 새로 추가했습니다", g.label(), added);
				}
			}
			catch (RuntimeException e) {
				log.warn("{} 캐릭터 목록을 못 받았습니다: {}", g.label(), e.toString());
				failed.add(g.label());
				first = first == null ? e : first;
			}
		}
		int moved = legacy.migrate();
		if (moved > 0) {
			log.info("예전 주요 캐릭터 글 {}개를 목록 선택으로 옮겼습니다", moved);
		}
		if (first != null) {
			throw new IllegalStateException("캐릭터 목록 자동 갱신 실패: " + String.join(", ", failed), first);
		}
	}

}
