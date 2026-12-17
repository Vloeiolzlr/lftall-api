package com.lftall.account;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.report.ReportRepository;
import com.lftall.report.SanctionType;

/**
 * 회원 탈퇴 (6-9, #53 — 2026-10-13 결정)
 * - 본인 탈퇴 DELETE /api/me: 본문 없음 · 다시 묻지 않음 · 취소 없음 (탈퇴 대기 중엔 로그인이 막혀 있음)
 * - 클랜장(심사 중 · 인증 클랜)은 409 CLAN_LEADER — 넘기거나 해체한 뒤 탈퇴. 관리자 탈퇴 처리는 막지 않음
 * - 바로: 탈퇴 대기 + 세션 끊기, 심사 중 지원 취소, 대기 신청 철회 · 마감, 클랜 나가기, 게시판 글 마감,
 *   프로필 · 구단 · 모집 글 숨김(404), 열린 공고 마감
 * - 30일 뒤: PurgeService 가 개인정보를 지우고 DELETED
 */
@Service
public class WithdrawService {

	/** 회원 관리 이력의 사유 (관리자 없이) */
	static final String SELF = "본인 탈퇴";

	private final WithdrawRepository repo;
	private final ReportRepository sanctions;

	public WithdrawService(WithdrawRepository repo, ReportRepository sanctions) {
		this.repo = repo;
		this.sanctions = sanctions;
	}

	/** 본인 탈퇴. 관리자 계정은 403 · 이미 탈퇴 대기면 409 (세션이 끊겨서 보통은 401) */
	@Transactional
	public void withdrawSelf(UUID userId, User.Role role) {
		if (role == User.Role.ADMIN) {
			throw ApiException.forbidden();
		}
		User.Status status = repo.lockStatus(userId).orElseThrow(ApiException::unauthorized);
		if (status != User.Status.ACTIVE && status != User.Status.SUSPENDED) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_WITHDRAWING", "이미 탈퇴 처리 중인 계정입니다");
		}
		if (repo.leadsClan(userId)) {
			throw new ApiException(HttpStatus.CONFLICT, "CLAN_LEADER", "클랜장을 넘기거나 클랜을 해체한 뒤 탈퇴할 수 있습니다");
		}
		begin(userId);
		sanctions.sanction(userId, SanctionType.WITHDRAW, null, null, SELF, null, null, null, null);
	}

	/** 탈퇴 대기로 바꾸고 바로 정리할 것 정리. 관리자 탈퇴 처리(MemberService)도 부름 — 부른 쪽 트랜잭션 안에서 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void begin(UUID userId) {
		repo.markWithdrawing(userId);
		repo.cancelApplications(userId);
		repo.closeRequests(userId);
		repo.closeBoardPosts(userId);
		repo.leaveClans(userId);
		repo.hideRecruits(userId);
		repo.hideProfile(userId);
		repo.hideOrg(userId);
	}

}
