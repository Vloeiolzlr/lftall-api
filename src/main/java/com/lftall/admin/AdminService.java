package com.lftall.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminDtos.AdminMe;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

/**
 * 지금 요청한 관리자 찾기. /api/admin/** 는 SecurityConfig 가 role ADMIN 만 들여보내고,
 * 여기서 관리자 줄이 ACTIVE 인지 한 번 더 봄 → 아니면 404 (관리자 API 는 403 대신 404)
 */
@Service
public class AdminService {

	private final AdminRepository admins;

	public AdminService(AdminRepository admins) {
		this.admins = admins;
	}

	@Transactional(readOnly = true)
	public Admin current(AuthSession session) {
		if (session == null) {
			throw ApiException.notFound();
		}
		return admins.byUser(session.userId()).filter(a -> a.status() == AdminStatus.ACTIVE)
				.orElseThrow(ApiException::notFound);
	}

	/** SUPER 만 되는 처리 (영구 정지 · 탈퇴 · 공고 삭제 · 관리자 계정 · 처리 기록 전체) — 뒤 단계에서 씀 */
	public Admin requireSuper(AuthSession session) {
		Admin a = current(session);
		if (!a.isSuper()) {
			throw ApiException.notFound();
		}
		return a;
	}

	public AdminMe me(AuthSession session) {
		Admin a = current(session);
		return new AdminMe(a.id().toString(), a.name(), a.level().name());
	}

}
