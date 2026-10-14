package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

// 4-3 통합 테스트: 관리 화면 → 운영진 임명 → 모집 설정 (운영진) · 이름 · 태그 (클랜장, 30일에 1번) → 내보내기 (팀장 넘어감,
// 바로 재신청) → 클랜장 넘기기 → 해체. 권한 없는 사람 · 다른 클랜 운영진 · 형식 오류는 거절. 클랜원 · 운영진 본인 탈퇴 (클랜장은 409)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanManageFlowTest {

	static final String JOIN_OW = """
			{"game":"OW2","position":"tank","tier":"diamond","message":"Weekday evenings, mic ok"}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 관리_설정_역할_내보내기_넘기기_해체() throws Exception {
		Cookie leader = signupPlayer("manage-leader@lftall.gg", "ManageLeader");
		String clanId = approvedClan(leader, "Manage Clan", "MGC", "1129384756102936001");
		Cookie a = member("manage-a@lftall.gg", "ManageA");
		Cookie b = member("manage-b@lftall.gg", "ManageB");
		join(a, clanId).andExpect(status().isNoContent());
		join(b, clanId).andExpect(status().isNoContent());

		// 관리 화면: 대기 신청 2건 (디스코드 · 대전 경험 포함)
		mvc.perform(get("/api/clans/me/manage").cookie(leader))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.clan.clanId").value(clanId))
				.andExpect(jsonPath("$.myRole").value("leader"))
				.andExpect(jsonPath("$.myPlayerId").value(playerId("ManageLeader")))
				.andExpect(jsonPath("$.requests.length()").value(2))
				.andExpect(jsonPath("$.requests[0].discord").value("manage-b"))
				.andExpect(jsonPath("$.requests[0].warMatches").value(0))
				.andExpect(jsonPath("$.requests[0].game").value("오버워치 2"));
		approveAll(leader, clanId);

		// 운영진 임명 → a 도 관리 화면
		setRole(leader, clanId, playerId("ManageA"), "STAFF").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/me/manage").cookie(a)).andExpect(jsonPath("$.myRole").value("staff"));

		// 모집 설정은 운영진도: 발로란트 팀 열기 · 대표 팀 닫기 · 응답 안내 · autoDecline (저장만)
		settings(a, clanId, """
				{"recruit":{"발로란트":{"open":true,"want":["sentinel"],"minTier":"gold"}},
				 "response":"usually within a day","autoDecline":true}""").andExpect(status().isNoContent());
		settings(a, clanId, """
				{"open":false}""").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(a))
				.andExpect(jsonPath("$.divisions[1].recruit.open").value(true))
				.andExpect(jsonPath("$.divisions[1].recruit.want[0]").value("sentinel"))
				.andExpect(jsonPath("$.recruiting.open").value(false))
				.andExpect(jsonPath("$.recruiting.response").value("usually within a day"));
		assertThat(jdbc.queryForObject("SELECT auto_decline FROM clans WHERE id = ?::uuid", Boolean.class, clanId))
			.isTrue();

		// 이름 · 태그는 클랜장만, 30일에 1번. 소개는 언제든
		settings(leader, clanId, """
				{"name":"Manage Clan X","tag":"MGX","open":true}""").andExpect(status().isNoContent());
		settings(leader, clanId, """
				{"tag":"MGY"}""").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NAME_CHANGE_TOO_SOON"));
		settings(leader, clanId, """
				{"intro":"new intro","schedule":"Tue Thu 21:00 KST"}""").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId))
				.andExpect(jsonPath("$.tag").value("MGX"))
				.andExpect(jsonPath("$.name").value("Manage Clan X"))
				.andExpect(jsonPath("$.intro").value("new intro"))
				.andExpect(jsonPath("$.recruiting.open").value(true));

		// 내보내기 (운영진 → 클랜원). b 가 팀장이던 발로란트 팀은 클랜장에게, b 는 바로 다시 신청 가능
		jdbc.update("""
				UPDATE clan_teams SET lead_user_id = (SELECT id FROM users WHERE email = 'manage-b@lftall.gg')
				WHERE clan_id = ?::uuid AND game = 'VAL'""", clanId);
		kick(a, clanId, playerId("ManageB")).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(jsonPath("$.members[?(@.nickname == 'ManageB')]").isEmpty())
				.andExpect(jsonPath("$.divisions[1].leadId").value(playerId("ManageLeader")));
		join(b, clanId).andExpect(status().isNoContent());

		// 클랜장 넘기기 → a 가 클랜장, 나는 운영진
		transfer(leader, clanId, playerId("ManageA")).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/me/manage").cookie(leader)).andExpect(jsonPath("$.myRole").value("staff"));
		mvc.perform(get("/api/clans/" + clanId))
				.andExpect(jsonPath("$.leaderName").value("ManageA"))
				.andExpect(jsonPath("$.members[0].role").value("LEADER"));

		// 해체 (새 클랜장만) → 프로필 404, 관리 화면 404, 대기 신청 마감, 클랜원 · 명단 비움, 태그 다시 쓸 수 있음
		disband(leader, clanId).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_LEADER"));
		disband(a, clanId).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clans/me/manage").cookie(a)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM requests WHERE to_clan_id = ?::uuid AND status = 'PENDING'""", Integer.class,
				clanId)).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_team_members WHERE clan_id = ?::uuid",
				Integer.class, clanId)).isZero();
		createClan(b, "Reborn Clan", "MGX", "1129384756102936001").andExpect(status().isOk());
	}

	@Test
	void 관리_권한_거절() throws Exception {
		Cookie leader = signupPlayer("manage-deny-leader@lftall.gg", "DenyLeader");
		String clanId = approvedClan(leader, "Deny Manage", "DMC", "1129384756102936002");
		Cookie staff = member("manage-deny-staff@lftall.gg", "DenyStaff");
		Cookie m = member("manage-deny-member@lftall.gg", "DenyMember");
		Cookie outsider = signupPlayer("manage-deny-out@lftall.gg", "DenyOutsider");
		join(staff, clanId).andExpect(status().isNoContent());
		join(m, clanId).andExpect(status().isNoContent());
		approveAll(leader, clanId);
		setRole(leader, clanId, playerId("DenyStaff"), "STAFF").andExpect(status().isNoContent());

		// 관리 화면: 비로그인 401, 남 · 클랜원 404
		mvc.perform(get("/api/clans/me/manage")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/clans/me/manage").cookie(outsider)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clans/me/manage").cookie(m)).andExpect(status().isNotFound());

		// 설정: 클랜원 403, 운영진이 이름 바꾸기 403, 형식 오류 400, 남의 태그 409
		settings(m, clanId, "{\"open\":false}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		settings(staff, clanId, "{\"name\":\"Hijack\"}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_LEADER"));
		settings(leader, clanId, "{\"recruit\":{\"LOL\":{\"open\":true,\"want\":[],\"minTier\":\"\"}}}")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		settings(leader, clanId, "{\"tag\":\"x\"}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_CLAN_TAG"));
		Cookie leader2 = signupPlayer("manage-deny-leader2@lftall.gg", "DenyLeader2");
		String clan2 = approvedClan(leader2, "Other Manage", "OMC", "1129384756102936003");
		settings(leader, clanId, "{\"tag\":\"omc\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CLAN_TAG_TAKEN"));

		// 역할: 운영진은 못 바꿈, LEADER 로는 못 바꿈
		setRole(staff, clanId, playerId("DenyMember"), "STAFF").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_LEADER"));
		setRole(leader, clanId, playerId("DenyMember"), "LEADER").andExpect(status().isBadRequest());

		// 내보내기: 운영진은 운영진 · 클랜장 못 내보냄, 클랜원 아니면 404
		setRole(leader, clanId, playerId("DenyMember"), "STAFF").andExpect(status().isNoContent());
		kick(staff, clanId, playerId("DenyMember")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_LEADER"));
		kick(staff, clanId, playerId("DenyLeader")).andExpect(status().isBadRequest());
		kick(leader, clanId, playerId("DenyOutsider")).andExpect(status().isNotFound());

		// 다른 클랜의 클랜장은 운영진 · 클랜장이 될 수 없음 (관리 클랜 1곳)
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role)
				SELECT ?::uuid, id, 'MEMBER' FROM users WHERE email = 'manage-deny-leader2@lftall.gg'""", clanId);
		setRole(leader, clanId, playerId("DenyLeader2"), "STAFF").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_CLAN_STAFF"));
		transfer(leader, clanId, playerId("DenyLeader2")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_CLAN_STAFF"));
		transfer(staff, clanId, playerId("DenyMember")).andExpect(status().isForbidden());

		// 해체: 운영진 403, 남의 클랜 403, 남의 심사 중 클랜 404, 내 심사 중 클랜은 해체(신청 취소) 가능
		disband(staff, clanId).andExpect(status().isForbidden());
		disband(leader, clan2).andExpect(status().isForbidden());
		Cookie pendingLeader = signupPlayer("manage-deny-pending@lftall.gg", "DenyPending");
		String pending = JsonPath.read(createClan(pendingLeader, "Pending Manage", "PMC", "1129384756102936004")
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		disband(leader, pending).andExpect(status().isNotFound());
		disband(pendingLeader, pending).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT status FROM clans WHERE id = ?::uuid", String.class, pending))
			.isEqualTo("DISBANDED");
	}

	@Test
	void 클랜원_탈퇴() throws Exception {
		Cookie leader = signupPlayer("leave-leader@lftall.gg", "LeaveLeader");
		String clanId = approvedClan(leader, "Leave Clan", "LVC", "1129384756102936005");
		Cookie a = member("leave-a@lftall.gg", "LeaveA");
		Cookie b = member("leave-b@lftall.gg", "LeaveB");
		Cookie outsider = signupPlayer("leave-out@lftall.gg", "LeaveOut");
		join(a, clanId).andExpect(status().isNoContent());
		join(b, clanId).andExpect(status().isNoContent());
		approveAll(leader, clanId);
		setRole(leader, clanId, playerId("LeaveB"), "STAFF").andExpect(status().isNoContent());

		// 클랜장은 탈퇴 못 함 (넘기기 · 해체 먼저), 클랜원이 아니면 403, 없는 클랜 · 비로그인
		leave(leader, clanId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("LEADER_CANNOT_LEAVE"));
		leave(outsider, clanId).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_MEMBER"));
		mvc.perform(delete("/api/clans/" + clanId + "/members/me")).andExpect(status().isUnauthorized());

		// 클랜원 a 탈퇴: a 가 팀장이던 발로란트 팀은 클랜장에게, 모든 팀 명단에서 빠짐, 클랜장 · 운영진에게 알림
		jdbc.update("""
				UPDATE clan_teams SET lead_user_id = (SELECT id FROM users WHERE email = 'leave-a@lftall.gg')
				WHERE clan_id = ?::uuid AND game = 'VAL'""", clanId);
		leave(a, clanId).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(jsonPath("$.members[?(@.nickname == 'LeaveA')]").isEmpty())
				.andExpect(jsonPath("$.divisions[1].leadId").value(playerId("LeaveLeader")));
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM clan_team_members tm JOIN users u ON u.id = tm.user_id
				WHERE tm.clan_id = ?::uuid AND u.email = 'leave-a@lftall.gg'""", Integer.class, clanId)).isZero();
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notifications n JOIN users u ON u.id = n.user_id
				WHERE u.email IN ('leave-leader@lftall.gg', 'leave-b@lftall.gg') AND n.title LIKE 'LeaveA님이 %탈퇴했어요'""",
				Integer.class)).isEqualTo(2);

		// 다시 탈퇴하면 403, 바로 다시 가입 신청 가능. 운영진 b 도 탈퇴 가능
		leave(a, clanId).andExpect(status().isForbidden());
		join(a, clanId).andExpect(status().isNoContent());
		leave(b, clanId).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/me/manage").cookie(b)).andExpect(status().isNotFound());
	}

	// ─────────── 도우미 ───────────

	/** 클랜 등록 → SQL 로 승인 (관리자 심사는 6단계). 오버워치 팀만 모집 중 */
	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(createClan(leader, name, tag, serverId).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("""
				UPDATE clan_teams SET status = 'ACTIVE', recruit_open = (game = 'OW2') WHERE clan_id = ?::uuid""",
				clanId);
		return clanId;
	}

	private ResultActions createClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		return mvc.perform(post("/api/clans").cookie(leader).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
				 "intro":"manage test","discordServerId":"%s"}""".formatted(name, tag, serverId)));
	}

	/** 가입 신청할 선수 (디스코드 연결까지 — POST /api/me/discord 는 아직 없어서 SQL 로) */
	private Cookie member(String email, String nickname) throws Exception {
		Cookie c = signupPlayer(email, nickname);
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
		return c;
	}

	private ResultActions join(Cookie who, String clanId) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content(JOIN_OW));
	}

	/** 관리 화면의 대기 신청을 모두 승인 */
	private void approveAll(Cookie leader, String clanId) throws Exception {
		String body = mvc.perform(get("/api/clans/me/manage").cookie(leader)).andReturn().getResponse()
				.getContentAsString();
		for (Object id : JsonPath.<java.util.List<Object>>read(body, "$.requests[*].requestId")) {
			mvc.perform(post("/api/clans/" + clanId + "/join-requests/" + id + "/approve").cookie(leader))
					.andExpect(status().isNoContent());
		}
	}

	private ResultActions settings(Cookie who, String clanId, String body) throws Exception {
		return mvc.perform(patch("/api/clans/" + clanId).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	private ResultActions setRole(Cookie who, String clanId, String playerId, String role) throws Exception {
		return mvc.perform(patch("/api/clans/" + clanId + "/members/" + playerId).cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"" + role + "\"}"));
	}

	private ResultActions kick(Cookie who, String clanId, String playerId) throws Exception {
		return mvc.perform(delete("/api/clans/" + clanId + "/members/" + playerId).cookie(who));
	}

	private ResultActions leave(Cookie who, String clanId) throws Exception {
		return mvc.perform(delete("/api/clans/" + clanId + "/members/me").cookie(who));
	}

	private ResultActions transfer(Cookie who, String clanId, String playerId) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/transfer").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"playerId\":\"" + playerId + "\"}"));
	}

	private ResultActions disband(Cookie who, String clanId) throws Exception {
		return mvc.perform(delete("/api/clans/" + clanId).cookie(who));
	}

	private String playerId(String nickname) {
		return jdbc.queryForObject("SELECT id::text FROM player_profiles WHERE nickname = ?", String.class, nickname);
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
