package com.lftall.admin;

import static com.lftall.common.error.ApiException.invalid;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import com.lftall.admin.MemberDtos.MemberProfile;
import com.lftall.admin.MemberDtos.OrgHidden;
import com.lftall.admin.MemberDtos.ProfileEditBody;
import com.lftall.admin.MemberRepository.Target;
import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgAdminService;
import com.lftall.player.ManagedPlayerService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 관리자 회원 프로필 수정 (#100, 2026-10-21 결정: 회원이 고치는 칸 전부). SUPER · OPERATOR 둘 다
 * - GET: 선수면 PlayerProfile, 구단이면 OrgProfile (본인이 보는 모양, 조회수 안 올림)
 * - PATCH: 회원 수정과 같은 검사 · 저장 (ManagedPlayerService · OrgAdminService), 사진 · 로고는 지우기만, 구단 인증 신청 칸은 무시
 * - 바뀐 칸이 있으면 처리 기록 "프로필 수정" (사유 · 바뀐 칸) + 회원 알림 (사유). 바뀐 게 없으면 아무것도 안 남김
 * - 없는 회원 · 관리자 404, 탈퇴 대기 409 MEMBER_WITHDRAWING
 */
@Service
public class MemberProfileService {

	/** 바뀐 칸 비교에서 뺌 (저장하면 저절로 바뀌는 값) */
	private static final Set<String> IGNORED = Set.of("views", "updatedAt", "isNew");

	private final MemberRepository repo;
	private final ManagedPlayerService players;
	private final OrgAdminService orgs;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public MemberProfileService(MemberRepository repo, ManagedPlayerService players, OrgAdminService orgs, AuditLog audit,
			ApplicationEventPublisher events, JsonMapper json) {
		this.repo = repo;
		this.players = players;
		this.orgs = orgs;
		this.audit = audit;
		this.events = events;
		this.json = json;
	}

	@Transactional(readOnly = true)
	public MemberProfile get(UUID memberId) {
		return current(memberId);
	}

	@Transactional
	public MemberProfile edit(Admin admin, UUID memberId, ProfileEditBody body, String ip) {
		Target t = repo.lock(memberId).orElseThrow(ApiException::notFound);
		if (t.status() == User.Status.WITHDRAWING) {
			throw new ApiException(HttpStatus.CONFLICT, "MEMBER_WITHDRAWING", "탈퇴 처리 중인 회원입니다");
		}
		MemberProfile before = current(memberId);
		MemberProfile after;
		if (before.player() != null) {
			if (body.player() == null) {
				throw invalid("선수 프로필은 player 로 보내 주세요");
			}
			after = new MemberProfile("PLAYER", players.adminUpdate(memberId, body.player()), null, null);
		}
		else {
			if (body.org() == null) {
				throw invalid("구단 정보는 org 로 보내 주세요");
			}
			after = new MemberProfile("ORG", null, orgs.adminUpdate(memberId, body.org()), before.orgHidden());
		}

		List<String> changed = changed(before, after);
		if (!changed.isEmpty()) {
			String reason = body.reason().strip();
			String name = after.player() != null ? after.player().nickname() : after.org().name();
			audit.write(admin, new Entry("프로필 수정", Category.CONTENT, Tone.hide, "USER", memberId.toString(),
					"회원 · " + name, reason + " — 바꾼 칸: " + String.join(", ", changed), "members"), ip);
			events.publishEvent(new AdminEvents.MemberProfileEdited(
					memberId, after.org() != null, reason, admin.userId()));
		}
		return after;
	}

	/** 선수 → 구단 순으로 찾음. 둘 다 없으면 (관리자 · 없는 회원) 404 */
	private MemberProfile current(UUID memberId) {
		var player = players.adminGet(memberId);
		if (player.isPresent()) {
			return new MemberProfile("PLAYER", player.get(), null, null);
		}
		return orgs.adminGet(memberId).map(o -> new MemberProfile("ORG", null, o, hidden(memberId)))
				.orElseThrow(ApiException::notFound);
	}

	/** 숨긴 구단이면 숨긴 시각 · 사유 (#193) */
	private OrgHidden hidden(UUID memberId) {
		var t = orgs.hideTarget(memberId);
		return t.hiddenAt() == null ? null : new OrgHidden(t.hiddenAt(), t.hiddenReason());
	}

	/** 응답 JSON 칸 이름 중 값이 달라진 것 (보낸 순서 아님, 응답 순서) */
	private List<String> changed(MemberProfile before, MemberProfile after) {
		Object b = before.player() != null ? before.player() : before.org();
		Object a = after.player() != null ? after.player() : after.org();
		Map<?, ?> bm = json.convertValue(b, Map.class);
		Map<?, ?> am = json.convertValue(a, Map.class);
		var out = new ArrayList<String>();
		for (Object key : am.keySet()) {
			if (!IGNORED.contains(key) && !Objects.equals(bm.get(key), am.get(key))) {
				out.add(key.toString());
			}
		}
		for (Object key : bm.keySet()) {
			if (!IGNORED.contains(key) && !am.containsKey(key)) {
				out.add(key.toString());
			}
		}
		return out;
	}

}
