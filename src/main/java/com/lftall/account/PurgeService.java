package com.lftall.account;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.lftall.account.PurgeRepository.StoredFile;
import com.lftall.upload.FileStorage;

/**
 * 탈퇴 대기 30일이 지난 회원의 개인정보 삭제 (6-9, #53 — 2026-10-13 결정). PurgeJob 이 매일 부름
 * - 지움: 이메일 · 비밀번호 · 이름 · 로그인 연결 · 알림 설정 · 받은 알림 · 디스코드 연결, 선수 프로필 내용, 지원 내역,
 *   구단 · 공고 · 받은 지원 · 인증 서류, 올린 파일(저장소의 파일까지)
 * - 남김: 회원 줄(DELETED), 신고 · 제재 이력, 처리 기록, 대전 결과 · 명단 · 스크린샷, 게시판 글("탈퇴한 회원")
 * - 회원마다 트랜잭션 하나 — 한 명이 실패해도 나머지는 계속. 저장소 파일은 DB 가 끝난 뒤 지움 (실패하면 로그만)
 */
@Service
public class PurgeService {

	private static final Logger log = LoggerFactory.getLogger(PurgeService.class);

	/** 한 번에 지우는 최대 인원 (남으면 다음 날) */
	static final int BATCH = 500;

	private final PurgeRepository repo;
	private final FileStorage storage;
	private final TransactionTemplate tx;

	public PurgeService(PurgeRepository repo, FileStorage storage, TransactionTemplate tx) {
		this.repo = repo;
		this.storage = storage;
		this.tx = tx;
	}

	/** 지운 회원 수 */
	public int purgeDue() {
		int done = 0;
		for (UUID userId : repo.due(BATCH)) {
			try {
				List<StoredFile> files = tx.execute(s -> purge(userId));
				if (files != null) {
					done++;
					deleteStored(userId, files);
				}
			}
			catch (RuntimeException e) {
				log.error("회원 {} 개인정보 삭제 실패 — 다음 작업 때 다시", userId, e);
			}
		}
		return done;
	}

	/** 한 명 지우기 → 저장소에서 지울 파일 (이미 지웠으면 null) */
	private List<StoredFile> purge(UUID userId) {
		if (!repo.lockDue(userId)) {
			return null;
		}
		List<StoredFile> files = repo.files(userId);
		repo.deleteOrg(userId);
		repo.deleteApplications(userId);
		repo.clearProfile(userId);
		repo.deleteFiles(userId);
		repo.deleteAccountData(userId);
		repo.anonymize(userId);
		return files;
	}

	private void deleteStored(UUID userId, List<StoredFile> files) {
		for (StoredFile f : files) {
			try {
				storage.delete(f.isPrivate(), f.key());
			}
			catch (RuntimeException e) {
				log.warn("회원 {} 파일 {} 을 저장소에서 지우지 못했습니다", userId, f.key(), e);
			}
		}
	}

}
