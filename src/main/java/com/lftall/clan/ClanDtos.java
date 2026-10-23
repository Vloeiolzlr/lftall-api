package com.lftall.clan;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 클랜 응답 · 요청 모양 — 프론트 src/lib/clans.ts 의 ClanProfile · ClanMember · ClanDivision · DiscordServerCheck,
 * src/lib/clan-list.ts 의 ListClan · ListTeam, src/lib/api.ts 의 createClan body 와 필드 이름 · 선택 여부를 같게.
 * 게임은 표시값("오버워치 2"), 서버는 코드(KR · ASIA · NA). 시각은 UTC ISO 8601 — BACKEND.md 10장
 */
public final class ClanDtos {

	private ClanDtos() {
	}

	/** POST /api/clans 요청. divisions = 게임 팀 1개 이상 (팀장은 만든 사람), logoUrl = 내가 CLAN_LOGO 로 올린 파일 (선택, #118) */
	public record ClanForm(String name, String tag, List<DivisionForm> divisions, String intro,
			String discordServerId, String logoUrl) {
	}

	/**
	 * POST /api/admin/managed-clans · PATCH …/{id} 요청 — 운영자가 대신 만드는 미가입 클랜 (#112).
	 * externalJoinUrl = "가입하러 가기" 주소 (https, 디스코드 초대 · 카카오톡 오픈채팅 등, 필수).
	 * logoUrl = 그 관리자가 CLAN_LOGO 로 올린 파일 (선택, #118) — 고칠 때 안 보내면(null) 그대로, "" = 지움
	 */
	public record ManagedClanForm(String name, String tag, String intro, List<DivisionForm> divisions,
			String externalJoinUrl, String logoUrl) {
	}

	/** { game, server } — game 은 코드(OW2) · 표시값(오버워치 2) 둘 다 받음 */
	public record DivisionForm(String game, String server) {
	}

	/** 등록 응답 { clanId } */
	public record Created(String clanId) {
	}

	/**
	 * DiscordServerCheck. 타입의 age("1년 2개월", 화면 문자열) 대신 createdAt(서버 생성 시각)을 내려 줌 —
	 * BACKEND.md 10장 (2026-10-12 결정). 프론트가 붙일 때 createdAt 으로 기간을 계산
	 */
	public record DiscordServerCheck(
			String serverId,
			String name,
			int members,
			Instant createdAt,
			boolean inviterIsAdmin,
			boolean recentActivity,
			boolean isNew) {

		/** 통과 조건: 멤버 5명 이상 · 초대한 사람이 관리자 · 최근 7일 활동 (BACKEND.md 4장 클랜) */
		public boolean passes() {
			return members >= DiscordServerChecker.MIN_MEMBERS && inviterIsAdmin && recentActivity;
		}
	}

	// ─────────── 클랜 찾기 ───────────

	/**
	 * ListClan — GET /api/clans (인증 클랜 + 대신 만든 클랜). managed = 운영자가 대신 만든 미가입 클랜 (#112, 아니면 빠짐),
	 * logoUrl = 클랜 로고 (#118, 없으면 빠짐)
	 */
	public record ListClan(
			String clanId,
			String tag,
			String name,
			String intro,
			int members,
			int activeHours,           // 마지막 활동 후 지난 시간 (시간 단위)
			List<ListTeam> teams,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean managed,
			@JsonInclude(JsonInclude.Include.NON_NULL) String logoUrl) {
	}

	/** ListTeam — want 는 모집 안 하면 null (타입대로 키는 남김). 대신 만든 클랜 팀은 레이팅 0 · 리그 null (#112) */
	public record ListTeam(
			String game,
			String server,
			int rating,
			int wins,
			int losses,
			List<String> want,
			boolean placing,           // 배치 5경기 전
			String league) {           // 배정 리그 · 아직 없으면 "배치 중"
	}

	// ─────────── 클랜 프로필 ───────────

	/**
	 * ClanProfile — GET /api/clans/{id}.
	 * discordInvite 는 클랜원에게만, requests 는 클랜장 · 운영진에게만, myRequestPending 은 클랜원이 아닌 선수에게만 (나머지는 빠짐).
	 * managed · externalJoinUrl("가입하러 가기" 주소)은 운영자가 대신 만든 미가입 클랜만 (#112) — 클랜원 · 레이팅 · 경기 없음.
	 * logoUrl = 클랜 로고 (#118, 없으면 빠짐)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ClanProfile(
			String clanId,
			String tag,
			String name,
			String game,               // 대표 팀(처음 만든 팀)
			String server,
			boolean verified,
			int foundedYear,
			String intro,
			String about,
			int rating,
			int division,              // 1 · 2부 — 클랜대전 전이라 2
			Rank rank,
			Record record,
			String schedule,
			String voice,
			String leaderName,
			String discordInvite,
			Recruiting recruiting,
			List<ClanMember> members,
			List<ClanDivision> divisions,
			List<ClanMatch> matches,   // 게임 팀마다 확정 경기 최근 20개 (7-13)
			List<JoinRequest> requests, // 대기 중인 가입 신청 — 클랜장 · 운영진에게만
			Boolean myRequestPending,
			Boolean managed,
			String externalJoinUrl,
			String logoUrl) {
	}

	public record Rank(int value, int of) {
	}

	/**
	 * ClanMatch — 확정된 클랜대전 한 경기. 타입의 date("2026.10.03", 화면 문자열) 대신 경기 시각 ISO,
	 * game(팀 게임 표시값)을 더해 프론트가 팀별로 거름 — BACKEND.md 10장 (7-13 결정). score · ratingDelta 는 이 클랜 기준
	 */
	public record ClanMatch(
			String matchId,
			String result,             // W · L
			Opponent opponent,
			String kind,               // 매치 · 시즌 리그
			String game,
			Instant date,
			String score,
			int ratingDelta) {
	}

	public record Opponent(String tag, String name) {
	}

	public record Record(int w, int l) {
	}

	/** recruiting — postingId 는 열려 있는 클랜원 모집 글이 있을 때만 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Recruiting(boolean open, List<String> positions, String minTier, String response,
			String postingId) {
	}

	/** ClanMember — position · tier 는 대표 팀 기준, games 는 팀별 [포지션, 티어] */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ClanMember(
			String playerId,
			String nickname,
			String role,               // LEADER · STAFF · MEMBER
			String position,
			String tier,
			int matches,
			Instant joinedAt,
			Map<String, List<String>> games) {
	}

	/** ClanDivision — 게임 팀. rank 는 클랜대전 단계에서 (지금은 null). 대신 만든 클랜 팀은 leadId · league null, 레이팅 0 */
	public record ClanDivision(
			String game,
			String server,
			String leadId,             // 팀장 playerId
			int rating,
			String league,
			DivisionRecruit recruit,
			Record record,
			Rank rank) {
	}

	public record DivisionRecruit(boolean open, List<String> want, String minTier) {
	}

	// ─────────── 가입 신청 ───────────

	/** POST /api/clans/{id}/join-requests 요청 — game 은 코드(OW2) · 표시값(오버워치 2) 둘 다 받음 */
	public record JoinForm(String game, String position, String tier, String message) {
	}

	/** JoinRequest — when 은 신청 시각 (UTC ISO, BACKEND.md 10장), game 은 들어가려는 팀 (표시값) */
	public record JoinRequest(
			String requestId,
			String playerId,
			String nickname,
			String position,
			String tier,
			Instant when,
			String message,
			String game) {
	}

	// ─────────── 클랜 관리 (#21) ───────────

	/**
	 * GET /api/clans/me/manage 응답. myRole 은 leader · staff (소문자, 타입 ClanManageRole).
	 * requests 는 관리 화면용 대기 신청 (대전 경험 · 디스코드 포함)
	 */
	public record ManageView(ClanProfile clan, List<ManageJoinRequest> requests, String myRole, String myPlayerId) {
	}

	/**
	 * ManageJoinRequest = JoinRequest + 대전 경험 · 디스코드. 타입의 experience("다른 클랜 12전", 화면 문자열) 대신
	 * warMatches(클랜대전 경기 수)를 내려 줌 — BACKEND.md 10장 (2026-10-12 결정). discord = 연결된 디스코드 아이디
	 */
	public record ManageJoinRequest(
			String requestId,
			String playerId,
			String nickname,
			String position,
			String tier,
			Instant when,
			String message,
			String game,
			int warMatches,
			String discord) {
	}

	/**
	 * PATCH /api/clans/{id} 요청 = Partial<ClanSettings> — 보낸 칸만 바꿈 (null = 그대로).
	 * recruit 는 게임 팀별 모집 (키는 게임 표시값 · 코드 둘 다), open · want · minTier 는 대표 팀 모집.
	 * name · tag · intro · schedule · logoUrl 은 클랜장만, 나머지(discordInvite 포함)는 운영진도.
	 * logoUrl = 내가 CLAN_LOGO 로 올린 파일, "" = 지움 (#118)
	 */
	public record ClanSettings(
			Map<String, DivisionRecruit> recruit,
			Boolean open,
			List<String> want,
			String minTier,
			Boolean autoDecline,
			String response,
			String name,
			String tag,
			String intro,
			String schedule,
			String discordInvite,      // discord.gg 초대 링크, "" = 지움 (클랜장 · 운영진, 7-13)
			String logoUrl) {
	}

	/** PATCH /api/clans/{id}/members/{playerId} 요청 { role } — STAFF · MEMBER */
	public record RoleForm(String role) {
	}

	/**
	 * GET /api/clans/{id}/discord — 관리 화면 디스코드 카드 (7-13). botPresent = 봇이 아직 서버에 있음,
	 * 봇이 없으면 name · members 는 null (디스코드가 알려 주지 않음)
	 */
	public record DiscordStatus(String serverId, String name, Integer members, boolean botPresent) {
	}

	/** POST /api/clans/{id}/transfer 요청 { playerId } */
	public record TransferForm(String playerId) {
	}

}
