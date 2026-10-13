package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.AdminAccountDtos;
import com.lftall.admin.Totp;
import com.lftall.common.mail.Mailer;

import jakarta.servlet.http.Cookie;

// 6-8 통합 테스트: 관리자 계정 (초대 메일 → 재발송 · 만료 → 수락 → 첫 로그인 2단계 등록 → 등급 · 비활성화 · 다시 켜기 ·
// 2단계 초기화 · 초대 취소 · 이름 수정 · 처리 기록) / 처리 기록 거르기 · CSV · 대시보드 · 사이드바 건수
// 대시보드가 건수를 세므로 이 클래스만 쓰는 DB 를 쓰고, 처리 기록 · 대시보드 테스트를 먼저 돌림 (기록이 섞이지 않게)
@SpringBootTest(properties = "lftall.test.db=admin-accounts")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AdminAccountFlowTest {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9_-]+)");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	Mailer mailer;

	@Test
	@Order(2)
	void 관리자_초대_수락_등급_비활성화() throws Exception {
		Cookie sup = admin("acc-super@lftall.gg", "준호", "SUPER");
		Cookie op = admin("acc-op@lftall.gg", "민지", "OPERATOR");
		signupPlayer("acc-player@lftall.gg", "AccPlayer");

		// SUPER 만 (운영자 · 비로그인 404)
		mvc.perform(get("/api/admin/admins").cookie(op)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/admins")).andExpect(status().isNotFound());
		invite(op, "도윤", "acc-new@lftall.gg", "OPERATOR").andExpect(status().isNotFound());

		// 초대 → 72시간 링크 메일
		String newId = JsonPath.read(invite(sup, "도윤", "Acc-New@lftall.gg", "OPERATOR").andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.adminId");
		String token1 = lastToken("acc-new@lftall.gg");
		invite(sup, "도윤", "acc-new@lftall.gg", "SUPER").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ADMIN_EMAIL_TAKEN"));
		invite(sup, "선수", "acc-player@lftall.gg", "OPERATOR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EMAIL_IN_USE"));
		invite(sup, "", "x@lftall.gg", "OPERATOR").andExpect(status().isBadRequest());
		invite(sup, "x", "x@lftall.gg", "ADMIN").andExpect(status().isBadRequest());

		Map<String, Object> invited = account(sup, newId);
		assertThat(invited).containsEntry("status", "INVITED").containsEntry("twoFactor", false)
				.containsEntry("email", "acc-new@lftall.gg").doesNotContainKeys("joinedAt", "disabled");
		@SuppressWarnings("unchecked")
		Map<String, Object> inv = (Map<String, Object>) invited.get("invite");
		assertThat(inv).containsEntry("by", "최고관리자 준호");
		assertThat(Instant.parse((String) inv.get("at")).plus(72, ChronoUnit.HOURS))
				.isCloseTo(Instant.parse((String) inv.get("expires")), org.assertj.core.api.Assertions.within(2, ChronoUnit.SECONDS));

		// 재발송 → 새 링크, 이전 링크 무효 / 만료 → 410, 다시 재발송하면 됨
		mvc.perform(post("/api/admin/admins/{id}/invite/resend", newId).cookie(sup)).andExpect(status().isNoContent());
		String token2 = lastToken("acc-new@lftall.gg");
		assertThat(token2).isNotEqualTo(token1);
		mvc.perform(get("/api/auth/admin/invite").param("token", token1)).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("INVITE_NOT_FOUND"));
		mvc.perform(get("/api/auth/admin/invite").param("token", token2)).andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("도윤")).andExpect(jsonPath("$.level").value("OPERATOR"));
		jdbc.update("UPDATE admin_accounts SET invite_expires_at = now() - interval '1 minute' WHERE id = ?::uuid", newId);
		mvc.perform(get("/api/auth/admin/invite").param("token", token2)).andExpect(status().isGone())
				.andExpect(jsonPath("$.code").value("INVITE_EXPIRED"));
		accept(token2, "password123").andExpect(status().isGone());
		mvc.perform(post("/api/admin/admins/{id}/invite/resend", newId).cookie(sup)).andExpect(status().isNoContent());
		String token3 = lastToken("acc-new@lftall.gg");

		// 수락 (비밀번호만) → 다시 수락 404 → 첫 로그인에서 인증 앱 등록
		accept(token3, "short").andExpect(status().isBadRequest());
		accept(token3, "password123").andExpect(status().isNoContent());
		accept(token3, "password123").andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/admins/{id}/invite/resend", newId).cookie(sup)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_INVITED"));
		Cookie doyun = firstLogin("acc-new@lftall.gg");
		mvc.perform(get("/api/admin/me").cookie(doyun)).andExpect(jsonPath("$.name").value("도윤"))
				.andExpect(jsonPath("$.level").value("OPERATOR"));
		Map<String, Object> joined = account(sup, newId);
		assertThat(joined).containsEntry("status", "ACTIVE").containsEntry("twoFactor", true)
				.containsEntry("lastLocation", "127.0.*.*").containsKeys("joinedAt", "lastLoginAt")
				.doesNotContainKey("invite");

		// 등급: 본인 409 · 바꾸면 바로 반영 (운영자 → 최고관리자 → 관리자 계정 화면이 열림)
		level(sup, adminId("acc-super@lftall.gg"), "OPERATOR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("SELF_CHANGE"));
		mvc.perform(get("/api/admin/admins").cookie(doyun)).andExpect(status().isNotFound());
		level(sup, newId, "SUPER").andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/admins").cookie(doyun)).andExpect(status().isOk());
		level(sup, newId, "SUPER").andExpect(status().isNoContent()); // 같은 등급 → 기록 없음
		level(sup, UUID.randomUUID().toString(), "SUPER").andExpect(status().isNotFound());

		// 비활성화 → 세션 즉시 폐기 · 로그인 불가 / 다시 켜기 → 2단계 다시 등록
		String opId = adminId("acc-op@lftall.gg");
		mvc.perform(post("/api/admin/admins/{id}/disable", opId).cookie(sup)).andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/me").cookie(op)).andExpect(status().isNotFound());
		mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"acc-op@lftall.gg\",\"password\":\"password123\"}"))
				.andExpect(status().isUnauthorized());
		@SuppressWarnings("unchecked")
		Map<String, Object> off = (Map<String, Object>) account(sup, opId).get("disabled");
		assertThat(off).containsEntry("by", "최고관리자 준호").containsEntry("reason", "");
		mvc.perform(post("/api/admin/admins/{id}/disable", opId).cookie(sup)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_ACTIVE"));
		mvc.perform(post("/api/admin/admins/{id}/enable", opId).cookie(sup)).andExpect(status().isNoContent());
		assertThat(account(sup, opId)).containsEntry("status", "ACTIVE").containsEntry("twoFactor", false)
				.doesNotContainKey("disabled");
		Cookie op2 = firstLogin("acc-op@lftall.gg");
		mvc.perform(get("/api/admin/me").cookie(op2)).andExpect(status().isOk());

		// 2단계 초기화 → 그 관리자 세션도 끊김 · 본인은 409
		mvc.perform(post("/api/admin/admins/{id}/reset-2fa", newId).cookie(sup)).andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/me").cookie(doyun)).andExpect(status().isNotFound());
		assertThat(account(sup, newId)).containsEntry("twoFactor", false);
		mvc.perform(post("/api/admin/admins/{id}/reset-2fa", adminId("acc-super@lftall.gg")).cookie(sup))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELF_CHANGE"));

		// 초대 취소 → 줄이 사라져 같은 이메일 다시 초대 가능
		String cancelId = JsonPath.read(invite(sup, "서연", "acc-cancel@lftall.gg", "OPERATOR")
				.andReturn().getResponse().getContentAsString(), "$.adminId");
		mvc.perform(delete("/api/admin/admins/{id}/invite", cancelId).cookie(sup)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/admin/admins/{id}/invite", opId).cookie(sup)).andExpect(status().isConflict());
		invite(sup, "서연", "acc-cancel@lftall.gg", "OPERATOR").andExpect(status().isCreated());

		// 이름 수정 (본인, 모든 관리자) → 회원 표시 이름도 · 예전 기록 이름은 그대로
		mvc.perform(patch("/api/admin/me").cookie(op2).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"민지2\"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/me").cookie(op2)).andExpect(jsonPath("$.name").value("민지2"));
		assertThat(jdbc.queryForObject("SELECT display_name FROM users WHERE email = 'acc-op@lftall.gg'", String.class))
				.isEqualTo("민지2");
		mvc.perform(patch("/api/admin/me").cookie(op2).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());

		// 처리 기록 (ADMIN · admins)
		assertThat(jdbc.queryForList("""
				SELECT action FROM audit_log WHERE category = 'ADMIN' AND link = 'admins' ORDER BY at, id""", String.class))
				.containsExactly("관리자 초대", "관리자 초대 재발송", "관리자 초대 재발송", "관리자 초대 수락", "관리자 등급 변경",
						"관리자 비활성화", "관리자 활성화", "관리자 2단계 인증 초기화", "관리자 초대", "관리자 초대 취소", "관리자 초대",
						"관리자 이름 변경");
		assertThat(jdbc.queryForObject("""
				SELECT note FROM audit_log WHERE action = '관리자 등급 변경'""", String.class)).isEqualTo("운영자 → 최고관리자");
		assertThat(jdbc.queryForObject("""
				SELECT actor_name FROM audit_log WHERE action = '관리자 이름 변경'""", String.class)).isEqualTo("운영자 민지");
	}

	@Test
	@Order(1)
	void 처리기록_CSV_대시보드() throws Exception {
		Cookie sup = admin("dash-super@lftall.gg", "준호", "SUPER");
		Cookie op = admin("dash-op@lftall.gg", "서연", "OPERATOR");
		UUID supId = UUID.fromString(adminId("dash-super@lftall.gg"));
		UUID opId = UUID.fromString(adminId("dash-op@lftall.gg"));

		// 이번 달 앞 기록을 넣을 수 있게 지난 기간 파티션 (운영에서는 PartitionJob 이 앞으로만 만듦)
		jdbc.execute("""
				DO $$ BEGIN EXECUTE format('CREATE TABLE IF NOT EXISTS audit_log_before PARTITION OF audit_log FOR VALUES FROM (%L) TO (%L)',
				  timestamptz '2000-01-01 00:00Z', date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'); END $$""");
		Instant now = Instant.now();
		audit(now.minus(60, ChronoUnit.DAYS), supId, "최고관리자 준호", "삭제", "IRREVERSIBLE", "suspend", "공고 · 불법 홍보", "법무 검토", "211.234.10.20");
		audit(now.minus(20, ChronoUnit.DAYS), opId, "운영자 서연", "반려", "REVIEW", "reject", "구단 인증 · Spark", "=HYPERLINK(\"x\")", "59.10.1.2");
		audit(now.minus(3, ChronoUnit.DAYS), opId, "운영자 서연", "숨김", "CONTENT", "hide", "공고 · \"급구\" 대리", "스팸", "2001:db8::1");
		audit(now, supId, "최고관리자 준호", "승인", "REVIEW", "approve", "구단 인증 · Overclock", "사업자등록증 확인", "175.223.4.5");

		// 운영자 404 · 거르기
		mvc.perform(get("/api/admin/audit").cookie(op)).andExpect(status().isNotFound());
		List<Map<String, Object>> all = auditList(sup, Map.of());
		assertThat(all).extracting(e -> e.get("action")).containsExactly("승인", "숨김", "반려", "삭제");
		assertThat(all.get(0)).containsEntry("actor", "최고관리자 준호").containsEntry("tone", "approve")
				.containsEntry("target", "구단 인증 · Overclock").containsEntry("ip", "175.223.*.*").containsEntry("link", "verify");
		assertThat(Instant.parse((String) all.get(0).get("at"))).isCloseTo(now, org.assertj.core.api.Assertions.within(1, ChronoUnit.SECONDS));
		assertThat(all.get(1)).containsEntry("ip", "2001:db8:*");
		// 로컬 접속 IP 는 줄여 쓴 모양 · 풀어 쓴 모양이 같게, IPv4 를 담은 IPv6 는 IPv4 로
		assertThat(AdminAccountDtos.maskIp("::1")).isEqualTo("0:0:*");
		assertThat(AdminAccountDtos.maskIp("0:0:0:0:0:0:0:1")).isEqualTo("0:0:*");
		assertThat(AdminAccountDtos.maskIp("::ffff:1.2.3.4")).isEqualTo("1.2.*.*");
		assertThat(AdminAccountDtos.maskIp("example.com")).isEqualTo("*");
		assertThat(auditList(sup, Map.of("range", "TODAY"))).extracting(e -> e.get("action")).containsExactly("승인");
		assertThat(auditList(sup, Map.of("range", "7"))).hasSize(2);
		assertThat(auditList(sup, Map.of("range", "30", "kind", "REVIEW"))).extracting(e -> e.get("action"))
				.containsExactly("승인", "반려");
		assertThat(auditList(sup, Map.of("actor", "운영자 서연"))).hasSize(2);
		assertThat(auditList(sup, Map.of("q", "급구"))).extracting(e -> e.get("action")).containsExactly("숨김");
		assertThat(auditList(sup, Map.of("q", "%"))).isEmpty();
		mvc.perform(get("/api/admin/audit").param("range", "90").cookie(sup)).andExpect(status().isBadRequest());
		mvc.perform(get("/api/admin/audit").param("kind", "ETC").cookie(sup)).andExpect(status().isBadRequest());

		// CSV — BOM · 한국 시간 · IP 가림 · 따옴표 · 수식 막기 / 내보낸 사실도 기록
		var res = mvc.perform(get("/api/admin/audit/export").param("range", "30").param("actor", "운영자 서연").cookie(sup))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment; filename=\"lftall-audit-")))
				.andReturn().getResponse();
		assertThat(res.getContentType()).startsWith("text/csv");
		String csv = new String(res.getContentAsByteArray(), StandardCharsets.UTF_8);
		assertThat(csv).startsWith("﻿시각(KST),관리자,처리,대상,메모,접속 IP\r\n");
		String[] lines = csv.split("\r\n");
		assertThat(lines).hasSize(3);
		assertThat(lines[1]).contains("\"운영자 서연\",\"숨김\",\"공고 · \"\"급구\"\" 대리\"", "\"2001:db8:*\"");
		assertThat(lines[2]).contains("\"'=HYPERLINK(\"\"x\"\")\"", "\"59.10.*.*\"");
		assertThat(lines[2]).startsWith("\"" + now.minus(20, ChronoUnit.DAYS).atZone(KST).toLocalDate());
		assertThat(jdbc.queryForObject("SELECT note FROM audit_log WHERE action = '처리 기록 내보내기'", String.class))
				.isEqualTo("기간 30일 · 종류 전체 · 관리자 운영자 서연 · 2건");
		mvc.perform(get("/api/admin/audit/export").cookie(op)).andExpect(status().isNotFound());

		// 대시보드 재료: 선수 2 · 구단 1 (오늘 가입), 4일 된 구단 인증, 긴급 신고(사칭 의심 2), 오늘 끝나는 정지 1
		Cookie p1 = signupPlayer("dash-p1@lftall.gg", "DashOne");
		Cookie p2 = signupPlayer("dash-p2@lftall.gg", "DashTwo");
		signupOrg("dash-org@lftall.gg", "Busan Barrier");
		UUID orgId = jdbc.queryForObject("SELECT o.id FROM orgs o JOIN users u ON u.id = o.owner_user_id WHERE u.email = 'dash-org@lftall.gg'", UUID.class);
		jdbc.update("UPDATE orgs SET games = '{OW2}', level = 'AMATEUR' WHERE id = ?", orgId);
		jdbc.update("""
				INSERT INTO org_verifications (org_id, route, applicant_email, submitted_at)
				VALUES (?, 'BUSINESS', 'dash-org@lftall.gg', now() - interval '4 days')""", orgId);
		String target = JsonPath.read(mvc.perform(get("/api/players/me").cookie(p2)).andReturn().getResponse()
				.getContentAsString(), "$.playerId");
		Cookie p3 = signupPlayer("dash-p3@lftall.gg", "DashThree");
		report(p1, target, "사칭 의심").andExpect(status().isNoContent());
		report(p3, target, "사칭 의심").andExpect(status().isNoContent());
		jdbc.update("UPDATE report_cases SET urgent = true");
		jdbc.update("""
				UPDATE users SET status = 'SUSPENDED', suspended_until = ? WHERE email = 'dash-p3@lftall.gg'""",
				java.sql.Timestamp.from(LocalDate.now(KST).atTime(23, 59).atZone(KST).toInstant()));

		String dash = mvc.perform(get("/api/admin/dashboard").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$.today").value(LocalDate.now(KST).toString()))
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> todos = JsonPath.read(dash, "$.todos");
		assertThat(todos.get(0)).containsEntry("key", "verify").containsEntry("value", 1).containsEntry("flag", "3일 경과 1")
				.containsEntry("note", "가장 오래된 신청 · " + LocalDate.ofInstant(now.minus(4, ChronoUnit.DAYS), KST));
		assertThat(todos.get(1)).containsEntry("key", "reports").containsEntry("value", 1).containsEntry("flag", "긴급 1")
				.containsEntry("note", "사칭 의심");
		assertThat(todos.get(2)).containsEntry("key", "members").containsEntry("value", 1).doesNotContainKey("flag");
		List<Integer> signup = JsonPath.read(dash, "$.series.signup");
		assertThat(signup).hasSize(30);
		assertThat(signup.get(29)).isEqualTo(4); // 오늘 가입한 선수 3 · 구단 1 (관리자 제외)
		assertThat((List<?>) JsonPath.read(dash, "$.series.apply")).hasSize(30);
		assertThat((Integer) JsonPath.read(dash, "$.activePostings.value")).isZero();
		assertThat((Integer) JsonPath.read(dash, "$.activePostings.deltaPct")).isZero();
		List<Map<String, Object>> vq = JsonPath.read(dash, "$.verifyQueue");
		assertThat(vq).singleElement().satisfies(v -> assertThat(v).containsEntry("name", "Busan Barrier")
				.containsEntry("initials", "BB").containsEntry("meta", "오버워치 2 · 아마추어 · 서류 0개").containsEntry("ageDays", 4));
		List<Map<String, Object>> rq = JsonPath.read(dash, "$.reportQueue");
		assertThat(rq).singleElement().satisfies(r -> assertThat(r).containsEntry("kind", "프로필")
				.containsEntry("reason", "사칭 의심").containsEntry("urgent", true).containsEntry("meta", "신고 2")
				.containsKey("firstAt"));
		// 운영자는 본인 처리만, SUPER 는 전체 최근 5개
		List<Map<String, Object>> opRecent = JsonPath.read(dash, "$.audit");
		assertThat(opRecent).extracting(a -> a.get("actor")).containsOnly("운영자 서연");
		List<Map<String, Object>> supRecent = JsonPath.read(mvc.perform(get("/api/admin/dashboard").cookie(sup))
				.andReturn().getResponse().getContentAsString(), "$.audit");
		assertThat(supRecent).hasSize(5).first().satisfies(a -> assertThat(a).containsEntry("action", "처리 기록 내보내기"));
		mvc.perform(get("/api/admin/dashboard")).andExpect(status().isNotFound());

		// 사이드바 건수
		mvc.perform(get("/api/admin/counts").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$.verify").value(1)).andExpect(jsonPath("$.clans").value(0))
				.andExpect(jsonPath("$.disputes").value(0)).andExpect(jsonPath("$.reports").value(1));
	}

	// ─────────── 도우미 ───────────

	private ResultActions invite(Cookie who, String name, String email, String level) throws Exception {
		return mvc.perform(post("/api/admin/admins/invite").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"%s\",\"email\":\"%s\",\"level\":\"%s\"}".formatted(name, email, level)));
	}

	private ResultActions level(Cookie who, String id, String level) throws Exception {
		return mvc.perform(patch("/api/admin/admins/{id}", id).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"level\":\"" + level + "\"}"));
	}

	private ResultActions accept(String token, String password) throws Exception {
		return mvc.perform(post("/api/auth/admin/invite/accept").contentType(MediaType.APPLICATION_JSON)
				.content("{\"token\":\"%s\",\"password\":\"%s\"}".formatted(token, password)));
	}

	private ResultActions report(Cookie who, String playerId, String reason) throws Exception {
		return mvc.perform(post("/api/reports").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"프로필\",\"targetId\":\"%s\",\"reason\":\"%s\",\"text\":\"\"}".formatted(playerId, reason)));
	}

	/** 마지막 초대 메일의 링크 토큰 */
	private String lastToken(String email) {
		List<Mailer.Mail> sent = mailer.sentTo(email);
		assertThat(sent).isNotEmpty();
		Mailer.Mail m = sent.getLast();
		assertThat(m.subject()).contains("초대");
		Matcher t = TOKEN.matcher(m.text());
		assertThat(t.find()).isTrue();
		assertThat(m.text()).contains("http://localhost:3000/admin/invite?token=");
		return t.group(1);
	}

	private Map<String, Object> account(Cookie who, String id) throws Exception {
		List<Map<String, Object>> list = JsonPath.read(mvc.perform(get("/api/admin/admins").cookie(who))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$");
		return list.stream().filter(a -> id.equals(a.get("adminId"))).findFirst().orElseThrow();
	}

	private List<Map<String, Object>> auditList(Cookie who, Map<String, String> params) throws Exception {
		var req = get("/api/admin/audit").cookie(who);
		params.forEach((k, v) -> req.param(k, v));
		List<Map<String, Object>> list = JsonPath.read(mvc.perform(req).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString(), "$");
		return list;
	}

	private void audit(Instant at, UUID adminId, String actor, String action, String category, String tone,
			String target, String note, String ip) {
		jdbc.update("""
				INSERT INTO audit_log (at, admin_id, actor_name, action, category, tone, target_label, note, ip, link)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::inet, ?)""", java.sql.Timestamp.from(at), adminId, actor, action,
				category, tone, target, note, ip, "REVIEW".equals(category) ? "verify" : "postings");
	}

	private String adminId(String email) {
		return jdbc.queryForObject("SELECT id::text FROM admin_accounts WHERE email = ?", String.class, email);
	}

	/** 2단계 인증 등록 전 관리자 로그인 → QR(otpauthUrl) 의 비밀 키로 코드 → 쿠키 */
	private Cookie firstLogin(String email) throws Exception {
		String body = mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.setup").value(true))
				.andReturn().getResponse().getContentAsString();
		String url = JsonPath.read(body, "$.otpauthUrl");
		String q = URLDecoder.decode(url.substring(url.indexOf('?') + 1), StandardCharsets.UTF_8);
		String secret = java.util.Arrays.stream(q.split("&")).filter(kv -> kv.startsWith("secret=")).findFirst()
				.orElseThrow().substring(7);
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + JsonPath.read(body, "$.challenge") + "\",\"code\":\""
						+ Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie admin(String email, String name, String level) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("password123"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, ?, 'ACTIVE', ?, now())""", userId, name, email, level, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"password123","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"password123","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
