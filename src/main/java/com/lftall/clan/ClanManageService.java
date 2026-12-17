package com.lftall.clan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos.ClanSettings;
import com.lftall.clan.ClanDtos.DiscordStatus;
import com.lftall.clan.ClanDtos.DivisionRecruit;
import com.lftall.clan.ClanDtos.ManageJoinRequest;
import com.lftall.clan.ClanDtos.ManageView;
import com.lftall.clan.ClanDtos.RoleForm;
import com.lftall.clan.ClanDtos.TransferForm;
import com.lftall.clan.ClanManageRepository.Managed;
import com.lftall.clan.ClanManageRepository.Target;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;

/**
 * 클랜 관리 (2026-10-12 결정, #21)
 * - 관리 화면은 인증 클랜의 클랜장 · 운영진만. 아니면 404 (프론트가 null 로 바꿈)
 * - 설정: 모집(팀별 recruit · 대표 팀 open/want/minTier) · response · autoDecline 은 운영진도,
 *   name · tag · intro · schedule 은 클랜장만 (403 NOT_CLAN_LEADER). 이름 · 태그는 합쳐서 30일에 1번 (409 NAME_CHANGE_TOO_SOON),
 *   관리자 재심사 없음. autoDecline 은 저장만 (차단은 티어 순서표를 만들 때)
 * - 역할 바꾸기 · 클랜장 넘기기는 클랜장만. 대상은 이 클랜 클랜원, 다른 클랜의 클랜장 · 운영진이면 409 ALREADY_CLAN_STAFF
 * - 내보내기: 클랜장은 운영진 · 클랜원, 운영진은 클랜원만. 팀장이던 팀은 클랜장에게. 바로 다시 신청 가능
 * - 탈퇴 (2026-10-14 결정): 클랜원 · 운영진 본인만, 클랜장은 409 LEADER_CANNOT_LEAVE (넘기기 · 해체 먼저).
 *   내보내기와 같이 모든 팀 명단에서 빠지고 팀장이던 팀은 클랜장에게, 바로 다시 신청 가능. 클랜장 · 운영진에게 알림
 * - 해체: 클랜장만, 심사 중 · 인증 클랜. DISBANDED 로 남기고 클랜원 · 명단은 지움, 대기 신청 · 열린 모집 글 마감
 * - 해체로 마감된 가입 신청은 신청자에게 마감 알림 (#33). 디스코드 역할 회수는 로그만 (5-2 단계)
 * - 디스코드 (7-13 결정): discordInvite 는 운영진도. discord.gg/코드 · discord.com/invite/코드 를 받아
 *   https://discord.gg/코드 로 저장, "" 는 지움, 그 밖은 400 DISCORD_INVITE_INVALID.
 *   봇 상태(GET /api/clans/{id}/discord)는 클랜장 · 운영진만, 봇이 없으면 botPresent=false
 */
@Service
public class ClanManageService {

	private static final Logger log = LoggerFactory.getLogger(ClanManageService.class);

	/** 디스코드 초대 링크 — 앞의 https:// · www. 는 있어도 없어도 됨 */
	private static final Pattern DISCORD_INVITE = Pattern.compile(
			"^(?:https?://)?(?:www\\.)?(?:discord\\.gg/|(?:discord|discordapp)\\.com/invite/)([A-Za-z0-9-]{2,32})/?$");

	private final ClanRepository clans;
	private final ClanManageRepository manage;
	private final ClanService profiles;
	private final ApplicationEventPublisher events;
	private final DiscordServerChecker discord;

	public ClanManageService(ClanRepository clans, ClanManageRepository manage, ClanService profiles,
			ApplicationEventPublisher events, DiscordServerChecker discord) {
		this.clans = clans;
		this.manage = manage;
		this.events = events;
		this.profiles = profiles;
		this.discord = discord;
	}

	/** GET /api/clans/me/manage */
	@Transactional(readOnly = true)
	public ManageView mine(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		Managed m = manage.managed(viewer.userId()).orElseThrow(ApiException::notFound);
		var requests = manage.pending(m.clanId()).stream()
			.map(p -> new ManageJoinRequest(p.id().toString(), p.playerId().toString(), p.nickname(), p.position(),
					p.tier(), p.createdAt(), p.message(), p.game() == null ? null : Game.valueOf(p.game()).label(),
					p.warMatches(), p.discord() == null ? "" : p.discord()))
			.toList();
		return new ManageView(profiles.get(m.clanId().toString(), viewer), requests, m.role().toLowerCase(),
				m.playerId().toString());
	}

	/** PATCH /api/clans/{id} — 보낸 칸만 바꿈 */
	@Transactional
	public void update(String id, AuthSession viewer, ClanSettings s) {
		ClanRow clan = approvedClan(id);
		String role = staffRole(clan.id(), viewer);
		if (s == null) {
			throw invalid("바꿀 설정을 보내 주세요");
		}
		boolean leaderFields = s.name() != null || s.tag() != null || s.intro() != null || s.schedule() != null
				|| s.logoUrl() != null;
		if (leaderFields && !"LEADER".equals(role)) {
			throw notLeader("이름 · 태그 · 소개 · 정기 활동 · 로고는 클랜장만 바꿀 수 있습니다");
		}

		// 이름 · 태그 (합쳐서 30일에 1번)
		String name = s.name() == null ? clan.name() : need(s.name(), 30, "클랜 이름(name)");
		String tag = s.tag() == null ? clan.tag() : s.tag().strip();
		if (!tag.matches("^[A-Za-z0-9]{2,5}$")) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLAN_TAG", "태그는 영문 · 숫자 2~5자입니다");
		}
		if (!name.equals(clan.name()) || !tag.equals(clan.tag())) {
			if (manage.nameChangedRecently(clan.id())) {
				throw new ApiException(HttpStatus.CONFLICT, "NAME_CHANGE_TOO_SOON", "이름 · 태그는 30일에 한 번 바꿀 수 있습니다");
			}
			if (manage.tagTakenByOther(tag, clan.id())) {
				throw tagTaken();
			}
			try {
				manage.rename(clan.id(), name, tag);
			}
			catch (DuplicateKeyException e) {
				throw tagTaken();
			}
		}
		if (s.intro() != null) {
			String intro = max(s.intro(), 500, "소개(intro)");
			manage.updateIntro(clan.id(), intro == null ? "" : intro);
		}
		if (s.schedule() != null) {
			manage.updateSchedule(clan.id(), max(s.schedule(), 200, "정기 활동(schedule)"));
		}
		if (s.logoUrl() != null) { // #118
			clans.updateLogo(clan.id(), profiles.logo(s.logoUrl(), clan.logoUrl(), viewer.userId()));
		}

		// 모집 (운영진도)
		if (s.response() != null) {
			manage.updateResponse(clan.id(), max(s.response(), 100, "응답 안내(response)"));
		}
		if (s.autoDecline() != null) {
			manage.updateAutoDecline(clan.id(), s.autoDecline());
		}
		if (s.discordInvite() != null) {
			manage.updateInvite(clan.id(), invite(s.discordInvite()));
		}
		List<TeamRow> teams = clans.teams(clan.id());
		TeamRow main = teams.getFirst();
		var touched = new ArrayList<String>();
		if (s.recruit() != null) {
			for (Map.Entry<String, DivisionRecruit> e : s.recruit().entrySet()) {
				String game = Game.parse(e.getKey()).orElseThrow(() -> invalid("게임(recruit 키)을 확인해 주세요")).name();
				TeamRow team = teams.stream().filter(t -> t.game().equals(game)).findFirst()
					.orElseThrow(() -> invalid("이 클랜에는 그 게임 팀이 없습니다"));
				DivisionRecruit r = e.getValue();
				if (r == null) {
					throw invalid("모집 설정(recruit)을 확인해 주세요");
				}
				manage.updateRecruit(team.id(), r.open(), want(r.want()), minTier(r.minTier()));
				touched.add(game);
			}
		}
		boolean mainFields = s.open() != null || s.want() != null || s.minTier() != null;
		if (mainFields && !touched.contains(main.game())) { // 같은 요청에 recruit[대표 게임]이 있으면 그쪽이 우선
			manage.updateRecruit(main.id(), s.open() != null ? s.open() : main.recruitOpen(),
					s.want() != null ? want(s.want()) : main.recruitWant(),
					s.minTier() != null ? minTier(s.minTier()) : main.recruitMinTier());
		}
	}

	/** GET /api/clans/{id}/discord — 봇이 클랜 디스코드 서버에 아직 있는지 (클랜장 · 운영진만) */
	@Transactional(readOnly = true)
	public DiscordStatus discordStatus(String id, AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		ClanRow clan = approvedClan(id);
		staffRole(clan.id(), viewer);
		return discord.check(clan.discordServerId(), viewer.userId())
			.map(c -> new DiscordStatus(clan.discordServerId(), c.name(), c.members(), true))
			.orElseGet(() -> new DiscordStatus(clan.discordServerId(), null, null, false));
	}

	/** PATCH /api/clans/{id}/members/{playerId} { role } — 클랜장만 */
	@Transactional
	public void setRole(String id, String playerId, AuthSession viewer, RoleForm f) {
		ClanRow clan = approvedClan(id);
		requireLeader(clan.id(), viewer);
		String role = f == null || f.role() == null ? "" : f.role().strip().toUpperCase();
		if (!role.equals("STAFF") && !role.equals("MEMBER")) {
			throw invalid("역할(role)은 STAFF · MEMBER 중 하나입니다");
		}
		Target t = target(clan.id(), playerId);
		if ("LEADER".equals(t.role())) {
			throw invalid("클랜장 역할은 클랜장 넘기기로만 바꿀 수 있습니다");
		}
		if ("STAFF".equals(role) && manage.staffElsewhere(t.userId(), clan.id())) {
			throw staffElsewhere();
		}
		manage.setRole(clan.id(), t.userId(), role);
	}

	/** DELETE /api/clans/{id}/members/{playerId} — 클랜장은 운영진 · 클랜원, 운영진은 클랜원만 */
	@Transactional
	public void kick(String id, String playerId, AuthSession viewer) {
		ClanRow clan = approvedClan(id);
		String role = staffRole(clan.id(), viewer);
		Target t = target(clan.id(), playerId);
		if ("LEADER".equals(t.role())) {
			throw invalid("클랜장은 내보낼 수 없습니다");
		}
		if ("STAFF".equals(role) && !"MEMBER".equals(t.role())) {
			throw notLeader("운영진은 클랜원만 내보낼 수 있습니다");
		}
		manage.kick(clan.id(), t.userId(), clan.leaderUserId());
		log.info("clan {} kicked user {} — 디스코드 클랜원 역할 회수 · 알림은 5단계", clan.id(), t.userId());
	}

	/** DELETE /api/clans/{id}/members/me — 본인 탈퇴 */
	@Transactional
	public void leave(String id, AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		ClanRow clan = approvedClan(id);
		String role = clans.roleOf(clan.id(), viewer.userId())
			.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_MEMBER", "이 클랜의 클랜원이 아닙니다"));
		if ("LEADER".equals(role)) {
			throw new ApiException(HttpStatus.CONFLICT, "LEADER_CANNOT_LEAVE",
					"클랜장은 탈퇴할 수 없습니다. 클랜장을 넘기거나 클랜을 해체해 주세요");
		}
		String nickname = manage.nickname(viewer.userId());
		manage.kick(clan.id(), viewer.userId(), clan.leaderUserId());
		events.publishEvent(new ClanEvents.MemberLeft(clan.id(), clan.tag(), clan.name(), nickname, viewer.userId()));
		log.info("clan {} member {} left — 디스코드 클랜원 역할 회수는 로그만", clan.id(), viewer.userId());
	}

	/** POST /api/clans/{id}/transfer { playerId } — 클랜장만, 나는 운영진이 됨 */
	@Transactional
	public void transfer(String id, AuthSession viewer, TransferForm f) {
		ClanRow clan = approvedClan(id);
		requireLeader(clan.id(), viewer);
		Target t = target(clan.id(), f == null ? null : f.playerId());
		if (t.userId().equals(viewer.userId())) {
			throw invalid("이미 클랜장입니다");
		}
		if (manage.staffElsewhere(t.userId(), clan.id())) {
			throw staffElsewhere();
		}
		manage.transfer(clan.id(), viewer.userId(), t.userId());
	}

	/** DELETE /api/clans/{id} — 클랜장만 · 되돌릴 수 없음 (심사 중 클랜이면 신청 취소) */
	@Transactional
	public void disband(String id, AuthSession viewer) {
		ClanRow clan = clans.findById(uuid(id)).orElseThrow(ApiException::notFound);
		boolean leader = viewer.userId().equals(clan.leaderUserId());
		boolean live = "APPROVED".equals(clan.status()) || "PENDING".equals(clan.status());
		if (!live || (!leader && "PENDING".equals(clan.status()))) {
			throw ApiException.notFound(); // 남의 심사 중 클랜은 있는지도 숨김 (프로필과 같음)
		}
		requireLeader(clan.id(), viewer);
		events.publishEvent(new RequestEvents.Closed(manage.disband(clan.id()), viewer.userId()));
		log.info("clan {} disbanded — 디스코드 역할 회수는 5-2 단계", clan.id());
	}

	// ─────────── 안쪽 ───────────

	/** 초대 링크 → https://discord.gg/코드, "" 는 지움(null) */
	private static String invite(String raw) {
		String v = raw.strip();
		if (v.isEmpty()) {
			return null;
		}
		Matcher m = DISCORD_INVITE.matcher(v);
		if (!m.matches()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "DISCORD_INVITE_INVALID",
					"디스코드 초대 링크(discord.gg/…)를 넣어 주세요");
		}
		return "https://discord.gg/" + m.group(1);
	}

	/** 인증 클랜만 (심사 중 · 반려 · 해체 · 없는 클랜은 404) */
	private ClanRow approvedClan(String id) {
		ClanRow c = clans.findById(uuid(id)).orElseThrow(ApiException::notFound);
		if (!"APPROVED".equals(c.status())) {
			throw ApiException.notFound();
		}
		return c;
	}

	/** 클랜장 · 운영진이면 역할, 아니면 403 NOT_CLAN_STAFF */
	private String staffRole(UUID clanId, AuthSession viewer) {
		return clans.roleOf(clanId, viewer.userId()).filter(r -> !"MEMBER".equals(r))
			.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "클랜장 · 운영진만 할 수 있습니다"));
	}

	private void requireLeader(UUID clanId, AuthSession viewer) {
		if (!"LEADER".equals(staffRole(clanId, viewer))) {
			throw notLeader("클랜장만 할 수 있습니다");
		}
	}

	/** playerId 로 이 클랜 클랜원 찾기 — 없으면 404 */
	private Target target(UUID clanId, String playerId) {
		if (playerId == null || playerId.isBlank()) {
			throw invalid("대상(playerId)을 보내 주세요");
		}
		return manage.member(clanId, uuid(playerId.strip())).orElseThrow(ApiException::notFound);
	}

	/** 원하는 포지션 — 빈 값 빼고 10개까지 */
	private static List<String> want(List<String> want) {
		if (want == null) {
			return List.of();
		}
		var out = new ArrayList<String>();
		for (String w : want) {
			String t = w == null ? "" : w.strip();
			if (t.isEmpty()) {
				continue;
			}
			if (t.length() > 30) {
				throw invalid("포지션(want) 은 30자까지입니다");
			}
			out.add(t);
		}
		if (out.size() > 10) {
			throw invalid("포지션(want) 은 10개까지입니다");
		}
		return out;
	}

	private static String minTier(String v) {
		return max(v, 30, "최소 티어(minTier)");
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static String need(String v, int maxLength, String name) {
		String t = max(v, maxLength, name);
		if (t == null) {
			throw invalid(name + " 을 입력해 주세요");
		}
		return t;
	}

	/** 앞뒤 공백 자르고 길이 확인. 비면 null */
	private static String max(String v, int maxLength, String name) {
		String t = v == null ? "" : v.strip();
		if (t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t.isEmpty() ? null : t;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException notLeader(String message) {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_LEADER", message);
	}

	private static ApiException staffElsewhere() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAN_STAFF", "다른 클랜의 클랜장이나 운영진입니다");
	}

	private static ApiException tagTaken() {
		return new ApiException(HttpStatus.CONFLICT, "CLAN_TAG_TAKEN", "이미 쓰고 있는 태그입니다");
	}

}
