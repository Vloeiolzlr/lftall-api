package com.lftall.admin;

import java.util.List;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.MemberRepository.Target;
import com.lftall.auth.SessionService;
import com.lftall.auth.User;
import com.lftall.auth.User.Role;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerService;

/**
 * 잘못 가입한 회원 역할 바꾸기 (#144, 2026-12-02 결정). SUPER · OPERATOR 둘 다
 * - 회원이 contact@lftall.com 으로 요청 → 관리자 회원 상세 "역할 변경" (사유 필수)
 * - 지금 역할로 쌓인 활동이 있으면 409 ROLE_HAS_ACTIVITY (무엇 때문인지 메시지에). 주최자는 올린 대회 글 (#146)
 * - 예전 역할 줄(빈 선수 프로필 · 구단) 지우고 새 역할 줄 만들기: 선수 = 프로필 줄 (닉네임 겹치면 숫자 4자리),
 *   구단 = 구단 줄 (이름만), 주최자 = 없음. 이름은 지금 users.display_name
 * - 그 회원 세션 전부 끊기 → 다시 로그인하면 새 역할 쿠키
 * - 처리 기록 "역할 변경 (선수 → 주최자)" + 사유, 회원 알림 (NOTICE, 스위치 무시 DM + 이메일)
 * - 없는 회원 · 관리자 · 개인정보 지운 회원 404, 탈퇴 대기 409 MEMBER_WITHDRAWING, 같은 역할 400 SAME_ROLE
 */
@Service
public class MemberRoleService {

	static final Set<Role> ROLES = EnumSet.of(Role.PLAYER, Role.ORG, Role.HOST);
	/** 선수 닉네임 길이 (가입 SignupBody.nickname 과 같음) */
	static final int NICKNAME_MAX = 30;

	private final MemberRepository members;
	private final MemberRoleRepository repo;
	private final PlayerService players;
	private final SessionService sessions;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;

	public MemberRoleService(MemberRepository members, MemberRoleRepository repo, PlayerService players,
			SessionService sessions, AuditLog audit, ApplicationEventPublisher events) {
		this.members = members;
		this.repo = repo;
		this.players = players;
		this.sessions = sessions;
		this.audit = audit;
		this.events = events;
	}

	@Transactional
	public void change(Admin admin, UUID id, String newRole, String reason, String ip) {
		Role to = Enums.of(Role.class, newRole == null ? "" : newRole.strip().toUpperCase(Locale.ROOT));
		if (!ROLES.contains(to)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "role 은 PLAYER · ORG · HOST 중 하나입니다");
		}
		Target t = members.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() == User.Status.WITHDRAWING) {
			throw new ApiException(HttpStatus.CONFLICT, "MEMBER_WITHDRAWING", "탈퇴 처리 중인 회원입니다");
		}
		Role from = repo.role(t.id());
		if (from == to) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "SAME_ROLE", "이미 " + label(to) + " 회원입니다");
		}
		List<String> activity = switch (from) {
			case PLAYER -> repo.playerActivity(t.id());
			case ORG -> repo.orgActivity(t.id());
			default -> repo.hostActivity(t.id()); // HOST — 올린 대회 글 (#146)
		};
		if (!activity.isEmpty()) {
			throw new ApiException(HttpStatus.CONFLICT, "ROLE_HAS_ACTIVITY",
					label(from) + " 활동이 있어 바꿀 수 없어요: " + String.join(", ", activity));
		}

		// 예전 역할 줄 지우기 → 역할 바꾸기 → 새 역할 줄
		if (from == Role.PLAYER) {
			repo.deletePlayerProfile(t.id());
		}
		else if (from == Role.ORG) {
			repo.deleteOrg(t.id());
		}
		repo.setRole(t.id(), to);
		String name = repo.displayName(t.id());
		if (to == Role.PLAYER) {
			String nick = name.length() > NICKNAME_MAX ? name.substring(0, NICKNAME_MAX) : name;
			players.createForSignup(t.id(), nick, null, true); // 겹치면 숫자 4자리, display_name 도 닉네임으로
		}
		else if (to == Role.ORG) {
			repo.insertOrg(t.id(), name);
		}

		sessions.revokeAll(t.id());
		String note = reason.strip();
		audit.write(admin, new Entry("역할 변경 (" + label(from) + " → " + label(to) + ")", Category.CONTENT, Tone.hide,
				"USER", t.id().toString(), "회원 · " + t.name(), note, "members"), ip);
		events.publishEvent(new AdminEvents.MemberRoleChanged(t.id(), label(to), to, note, admin.userId()));
	}

	/** PLAYER → "선수", ORG → "구단", HOST → "주최자" */
	static String label(Role role) {
		return switch (role) {
			case PLAYER -> "선수";
			case ORG -> "구단";
			case HOST -> "주최자";
			default -> role.name();
		};
	}

}
