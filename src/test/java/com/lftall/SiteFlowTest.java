package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;
import com.lftall.site.NoticeService;

import jakarta.servlet.http.Cookie;

// 6-7 통합 테스트: 배너 (업로드 · 슬롯 저장 · 순서 · 노출 판정 · 개수 제한 · 처리 기록) /
// 공지 (임시저장 → 띠 공지 게시 + 알림 · 잠금 → 이벤트 예약 → 예약 작업으로 게시 · 띠 이동 · 수신 동의자만 → 내리기 · 삭제 · 자동 종료)
// 공지 받는 사람 수를 세므로 이 클래스만 쓰는 DB 를 씀 (배너 테스트는 선수 · 구단을 만들지 않음)
@SpringBootTest(properties = "lftall.test.db=site")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SiteFlowTest {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	NoticeService notices;

	@Test
	void 배너_업로드_슬롯저장_노출() throws Exception {
		Cookie op = admin("site-op1@lftall.gg", "민지", "OPERATOR");
		LocalDate today = LocalDate.now(KST);

		// 비관리자 404 (로그인 안 해도) · 이미지 업로드 → 공개 주소
		mvc.perform(get("/api/admin/banners")).andExpect(status().isNotFound());
		String url = JsonPath.read(mvc.perform(multipart("/api/admin/uploads")
				.file(new MockMultipartFile("file", "히어로.png", "image/png", png())).cookie(op))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.url");
		assertThat(url).contains("/lftall-public").contains("/banner/").endsWith(".png");

		// 새 배너 2개 (노출 중 · 예약) — 아이디 "new-…" 는 새로 만듦
		save(op, "hero", List.of(
				banner("new-1", "OWCS 키비주얼", url, "https://owcs.kr", today.minusDays(1).toString(),
						today.toString(), true),
				banner("new-2", "트라이아웃", url, "/postings", today.plusDays(1).toString(), "", true)))
				.andExpect(status().isNoContent());
		String all = mvc.perform(get("/api/admin/banners").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$.band").isEmpty()).andExpect(jsonPath("$.list").isEmpty())
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> hero = JsonPath.read(all, "$.hero");
		assertThat(hero).extracting(b -> b.get("name")).containsExactly("OWCS 키비주얼", "트라이아웃");
		assertThat(hero.get(0)).containsEntry("start", today.minusDays(1).toString())
				.containsEntry("end", today.toString()).containsEntry("on", true).containsEntry("newTab", false);
		assertThat(hero.get(1)).containsEntry("end", "");
		String b1 = (String) hero.get(0).get("bannerId");
		String b2 = (String) hero.get(1).get("bannerId");
		assertThat(UUID.fromString(b1)).isNotNull();
		assertThat(Instant.parse((String) hero.get(0).get("updated"))).isBefore(Instant.now().plusSeconds(1));

		// 공개 — 종료일 당일까지 노출, 예약은 안 보임
		mvc.perform(get("/api/banners").param("slot", "hero")).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].bannerId").value(b1))
				.andExpect(jsonPath("$[0].href").value("https://owcs.kr")).andExpect(jsonPath("$[0].name").doesNotExist());
		mvc.perform(get("/api/banners")).andExpect(status().isBadRequest());

		// 순서 바꾸고 b2 를 지금부터 노출, b1 은 끔 → 공개에는 b2 만
		save(op, "hero", List.of(banner(b2, "트라이아웃", url, "/postings", "", "", true),
				banner(b1, "OWCS 키비주얼", url, "https://owcs.kr", today.minusDays(1).toString(), today.toString(),
						false)))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/banners").param("slot", "hero"))
				.andExpect(jsonPath("$[*].bannerId").value(org.hamcrest.Matchers.contains(b2)));

		// 잘못된 저장: 개수 제한 · 링크 · 이미지 없음 · 다른 슬롯 아이디 · 없는 슬롯
		var seven = java.util.stream.IntStream.range(0, 7)
				.mapToObj(i -> banner("new-" + i, "b" + i, url, "", "", "", true)).toList();
		save(op, "hero", seven).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BANNER_LIMIT"));
		save(op, "band", List.of(banner("new-1", "x", url, "http://plain.kr", "", "", true)))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		save(op, "band", List.of(banner("new-1", "x", "", "", "", "", true))).andExpect(status().isBadRequest());
		// 빠진 칸(alt · newTab)은 빈칸 · false 로 — 링크 검사까지 가서 VALIDATION_FAILED
		save(op, "band", List.of("{\"bannerId\":\"new-1\",\"name\":\"x\",\"imageUrl\":\"" + url
				+ "\",\"href\":\"http://plain.kr\",\"start\":\"\",\"end\":\"\",\"on\":true}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		save(op, "band", List.of(banner(b1, "x", url, "", "", "", true))).andExpect(status().isBadRequest());
		save(op, "side", List.of()).andExpect(status().isNotFound());

		// 지우기 = 목록에서 빼기
		save(op, "hero", List.of(banner(b2, "트라이아웃", url, "/postings", "", "", true)))
				.andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM banners WHERE slot = 'hero'", Long.class)).isEqualTo(1);

		// 처리 기록 (SITE)
		assertThat(jdbc.queryForList("""
				SELECT action FROM audit_log WHERE category = 'SITE' AND link = 'banners' ORDER BY at, id""", String.class))
				.containsExactly("배너 등록", "배너 등록", "배너 수정", "배너 수정", "배너 삭제");

		// 모바일 이미지 (7-15-6, #78): 띠 · 목록만, 없으면 "" · 히어로에 넣으면 400
		save(op, "band", List.of(banner("new-1", "띠", url, "/postings", "", "", true).replace("\"alt\":",
				"\"mobileImageUrl\":\"" + url + "\",\"alt\":"))).andExpect(status().isNoContent());
		save(op, "list", List.of(banner("new-1", "목록", url, "", "", "", true))).andExpect(status().isNoContent());
		mvc.perform(get("/api/banners").param("slot", "band")).andExpect(jsonPath("$[0].mobileImageUrl").value(url));
		mvc.perform(get("/api/banners").param("slot", "list")).andExpect(jsonPath("$[0].mobileImageUrl").value(""));
		mvc.perform(get("/api/admin/banners").cookie(op)).andExpect(jsonPath("$.band[0].mobileImageUrl").value(url))
				.andExpect(jsonPath("$.hero[0].mobileImageUrl").value(""));
		save(op, "hero", List.of(banner(b2, "트라이아웃", url, "/postings", "", "", true).replace("\"alt\":",
				"\"mobileImageUrl\":\"" + url + "\",\"alt\":"))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		String bandId = JsonPath.read(mvc.perform(get("/api/admin/banners").cookie(op)).andReturn().getResponse()
				.getContentAsString(), "$.band[0].bannerId");
		// 모바일 이미지만 빼도 "배너 수정"
		save(op, "band", List.of(banner(bandId, "띠", url, "/postings", "", "", true))).andExpect(status().isNoContent());
		mvc.perform(get("/api/banners").param("slot", "band")).andExpect(jsonPath("$[0].mobileImageUrl").value(""));
		assertThat(jdbc.queryForList("""
				SELECT action || ' ' || note FROM audit_log WHERE category = 'SITE' AND target_label LIKE '홈 띠 배너%'
				ORDER BY at, id""", String.class))
				.containsExactly("배너 등록 즉시 → 계속 · 모바일 이미지", "배너 수정 즉시 → 계속");
	}

	@Test
	void 공지_게시_알림_예약_내리기() throws Exception {
		Cookie sup = admin("site-super2@lftall.gg", "준호", "SUPER");
		Cookie p1 = signupPlayer("site-p1@lftall.gg", "SiteHaewol");
		signupPlayer("site-p2@lftall.gg", "SiteMint");
		signupOrg("site-org@lftall.gg", "Site Org");
		// p2: 디스코드 연결 + NOTICE 는 DM 만 + 이벤트 수신 동의, 구단: 이벤트 수신 동의
		UUID p2 = userId("site-p2@lftall.gg");
		jdbc.update("INSERT INTO user_identities (user_id, provider, provider_user_id, handle) VALUES (?, 'DISCORD', ?, '@mint')",
				p2, "300000000000000901");
		jdbc.update("INSERT INTO alert_prefs (user_id, kind, email, dm) VALUES (?, 'NOTICE', false, true)", p2);
		// p1 · 구단: NOTICE 이메일 켬 (기본은 꺼짐, 8-6)
		jdbc.update("""
				INSERT INTO alert_prefs (user_id, kind, email, dm)
				SELECT id, 'NOTICE', true, false FROM users WHERE email IN ('site-p1@lftall.gg', 'site-org@lftall.gg')""");
		jdbc.update("UPDATE users SET marketing_opt_in = true WHERE email IN ('site-p2@lftall.gg', 'site-org@lftall.gg')");

		// 받는 사람 수: 이메일 = p1 · 구단, DM = p2, ad = 이메일 받는 사람 중 동의 = 구단
		mvc.perform(get("/api/admin/notices/reach").param("audience", "ALL").cookie(sup)).andExpect(status().isOk())
				.andExpect(jsonPath("$.mail").value(2)).andExpect(jsonPath("$.dm").value(1))
				.andExpect(jsonPath("$.ad").value(1));
		mvc.perform(get("/api/admin/notices/reach").cookie(p1)).andExpect(status().isNotFound());

		// 임시저장 (새로 → 고치기). 프론트 임시저장은 sendNow 를 안 보냄
		String id = JsonPath.read(mvc.perform(post("/api/admin/notices").cookie(sup).contentType(MediaType.APPLICATION_JSON)
				.content(notice("new-1", "MAINT", "", "", "", true, false).replace(",\"sendNow\":false", "")))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.noticeId");
		mvc.perform(put("/api/admin/notices/" + id).cookie(sup).contentType(MediaType.APPLICATION_JSON)
				.content(notice(id, "MAINT", "Server maintenance", "", "", true, false)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.noticeId").value(id));
		mvc.perform(get("/api/notices/" + id)).andExpect(status().isNotFound());

		// 지금 게시 + 띠 + 알림 → 모두 사이트 알림, 이메일 · DM 은 스위치대로
		publish(sup, id, notice(id, "MAINT", "Server maintenance", "", "", true, true)).andExpect(status().isOk());
		assertThat(lastTitle("site-p1@lftall.gg")).isEqualTo("[점검] Server maintenance");
		assertThat(lastTitle("site-org@lftall.gg")).isEqualTo("[점검] Server maintenance");
		assertThat(channels("site-p1@lftall.gg")).containsExactly("EMAIL");
		assertThat(channels("site-p2@lftall.gg")).containsExactly("DM");
		Map<String, Object> n = adminNotice(sup, id);
		assertThat(n).containsEntry("status", "PUBLISHED").containsEntry("start", "").containsEntry("pinned", true)
				.containsKey("sent");
		mvc.perform(get("/api/notices/pinned")).andExpect(status().isOk()).andExpect(jsonPath("$.noticeId").value(id))
				.andExpect(jsonPath("$.publishedAt").value(LocalDate.now(KST).toString()))
				.andExpect(jsonPath("$.summary").doesNotExist()).andExpect(jsonPath("$.info").doesNotExist());

		// 다시 게시(수정)해도 알림은 다시 안 감 · 게시 중은 임시저장 · 삭제 409
		long before = notificationCount();
		publish(sup, id, notice(id, "MAINT", "Server maintenance (fixed)", "", "", true, true))
				.andExpect(status().isOk());
		assertThat(notificationCount()).isEqualTo(before);
		mvc.perform(put("/api/admin/notices/" + id).cookie(sup).contentType(MediaType.APPLICATION_JSON)
				.content(notice(id, "MAINT", "x", "", "", false, false))).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOTICE_NOT_DRAFT"));
		mvc.perform(delete("/api/admin/notices/" + id).cookie(sup)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOTICE_LIVE"));

		// 끝 시각이 지났거나 시작 ≥ 끝 → 400
		String past = LocalDateTime.now(KST).minusHours(1).format(LOCAL);
		publish(sup, "new-9", notice("new-9", "UPDATE", "late", "", past, false, false))
				.andExpect(status().isBadRequest());

		// 이벤트 예약 (선수 대상, 띠, 알림) → 공개엔 없음 · sent = 시작 시각
		String start = LocalDateTime.now(KST).plusHours(1).format(LOCAL);
		String eventId = JsonPath.read(publish(sup, "new-2", notice("new-2", "EVENT", "Goods event", start, "", true, true)
				.replace("\"ALL\"", "\"PLAYER\"")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.noticeId");
		Map<String, Object> e = adminNotice(sup, eventId);
		assertThat(e).containsEntry("status", "SCHEDULED").containsEntry("start", start)
				.containsEntry("audience", "PLAYER");
		assertThat(Instant.parse((String) e.get("sent")))
				.isEqualTo(LocalDateTime.parse(start, LOCAL).atZone(KST).toInstant());
		mvc.perform(get("/api/notices")).andExpect(jsonPath("$.length()").value(1));

		// 시작 시각이 됨 → 예약 작업: 게시 · 띠 이동 · 이벤트라 수신 동의한 선수(p2)만 알림
		jdbc.update("UPDATE notices SET start_at = now() - interval '1 minute', sent_at = now() - interval '1 minute' WHERE id = ?::uuid",
				UUID.fromString(eventId));
		notices.tick();
		assertThat(lastTitle("site-p2@lftall.gg")).isEqualTo("[이벤트] Goods event");
		assertThat(lastTitle("site-p1@lftall.gg")).isEqualTo("[점검] Server maintenance");
		mvc.perform(get("/api/notices/pinned")).andExpect(jsonPath("$.noticeId").value(eventId));
		assertThat(adminNotice(sup, id)).containsEntry("pinned", false).containsEntry("status", "PUBLISHED");
		mvc.perform(get("/api/notices").param("kind", "EVENT")).andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].noticeId").value(eventId));

		// 내리기 → 공개 404 · 또 내리기 409 · 종료는 삭제 가능
		mvc.perform(post("/api/admin/notices/" + id + "/end").cookie(sup)).andExpect(status().isNoContent());
		mvc.perform(get("/api/notices/" + id)).andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/notices/" + id + "/end").cookie(sup)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOTICE_NOT_LIVE"));
		mvc.perform(delete("/api/admin/notices/" + id).cookie(sup)).andExpect(status().isNoContent());

		// 끝 시각이 지남 → 예약 작업이 종료 (띠도 해제)
		jdbc.update("UPDATE notices SET start_at = now() - interval '2 hours', end_at = now() - interval '1 minute' WHERE id = ?::uuid",
				UUID.fromString(eventId));
		notices.tick();
		mvc.perform(get("/api/notices/pinned")).andExpect(status().isNotFound());
		assertThat(adminNotice(sup, eventId)).containsEntry("status", "ENDED").containsEntry("pinned", false);

		// 처리 기록 (SITE)
		assertThat(jdbc.queryForList("""
				SELECT action FROM audit_log WHERE category = 'SITE' AND link = 'notices' ORDER BY at, id""", String.class))
				.containsExactly("공지 임시저장", "공지 임시저장", "공지 게시", "공지 수정", "공지 예약", "공지 내리기", "공지 삭제");
	}

	// ─────────── 도우미 ───────────

	@Test
	void 공지_새글수_읽음은_계정기준() throws Exception {
		Cookie home = signupPlayer("site-read@lftall.gg", "SiteReader");

		// 로그인 없이는 401
		mvc.perform(get("/api/notices/unread")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/notices/seen")).andExpect(status().isUnauthorized());

		// 공지사항을 열면 0 (다른 테스트가 올린 공지가 있어도)
		mvc.perform(post("/api/notices/seen").cookie(home)).andExpect(status().isNoContent());
		unread(home, 0);

		// 새 공지 게시 → 1 (처리 기록을 세는 다른 테스트가 있어서 DB 에 바로 넣음)
		jdbc.update("INSERT INTO notices (kind, title, status, published_at) VALUES ('UPDATE', 'Read check', 'PUBLISHED', now())");
		unread(home, 1);

		// 다른 기기(새 세션)로 로그인해도 같은 1, 거기서 열면 집에서도 0
		Cookie pcRoom = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"site-read@lftall.gg\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getCookie("lftall_session");
		assertThat(pcRoom.getValue()).isNotEqualTo(home.getValue());
		unread(pcRoom, 1);
		mvc.perform(post("/api/notices/seen").cookie(pcRoom)).andExpect(status().isNoContent());
		unread(home, 0);

		// 아직 안 연 회원: 3일 이내 공지만 셈 — 5일 전 게시로 바꾸면 빠짐
		Cookie fresh = signupPlayer("site-read2@lftall.gg", "SiteReader2");
		int before = count(fresh);
		assertThat(before).isPositive();
		jdbc.update("UPDATE notices SET published_at = now() - interval '5 days' WHERE title = 'Read check'");
		unread(fresh, before - 1);

		// 공지 목록 개수를 보는 다른 테스트를 위해 지움
		jdbc.update("DELETE FROM notices WHERE title = 'Read check'");
	}

	private int count(Cookie user) throws Exception {
		return JsonPath.read(mvc.perform(get("/api/notices/unread").cookie(user)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.count");
	}

	private void unread(Cookie user, int expected) throws Exception {
		assertThat(count(user)).isEqualTo(expected);
	}

	private ResultActions save(Cookie admin, String slot, List<String> items) throws Exception {
		return mvc.perform(put("/api/admin/banners/" + slot).cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\":[" + String.join(",", items) + "]}"));
	}

	private static String banner(String id, String name, String imageUrl, String href, String start, String end,
			boolean on) {
		return """
				{"bannerId":"%s","name":"%s","imageUrl":"%s","alt":"alt","href":"%s","newTab":false,
				 "start":"%s","end":"%s","on":%s,"updated":"10.04 16:02","isNew":false}"""
				.formatted(id, name, imageUrl, href, start, end, on);
	}

	private ResultActions publish(Cookie admin, String id, String body) throws Exception {
		return mvc.perform(post("/api/admin/notices/" + id + "/publish").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** AdminNotice 모양 + sendNow (mail · dm 켬, 대상 ALL) */
	private static String notice(String id, String kind, String title, String start, String end, boolean pinned,
			boolean sendNow) {
		return """
				{"noticeId":"%s","kind":"%s","title":"%s","body":"Line one\\nLine two","pinned":%s,"start":"%s","end":"%s",
				 "status":"DRAFT","mail":true,"dm":true,"audience":"ALL","updated":"x","sendNow":%s}"""
				.formatted(id, kind, title, pinned, start, end, sendNow);
	}

	private Map<String, Object> adminNotice(Cookie admin, String id) throws Exception {
		List<Map<String, Object>> list = JsonPath.read(mvc.perform(get("/api/admin/notices").cookie(admin))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
				"$[?(@.noticeId == '" + id + "')]");
		return list.get(0);
	}

	private UUID userId(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
	}

	private String lastTitle(String email) {
		return jdbc.queryForObject("""
				SELECT n.title FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = ? ORDER BY n.created_at DESC, n.id DESC LIMIT 1""", String.class, email);
	}

	private List<String> channels(String email) {
		return jdbc.queryForList("""
				SELECT d.channel FROM notification_deliveries d JOIN users u ON u.id = d.user_id
				 WHERE u.email = ? AND d.status <> 'SKIPPED' ORDER BY d.channel""", String.class, email);
	}

	private long notificationCount() {
		return jdbc.queryForObject("SELECT count(*) FROM notifications", Long.class);
	}

	private static byte[] png() throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "png", out);
		return out.toByteArray();
	}

	private Cookie admin(String email, String name, String level) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, ?, 'ACTIVE', ?, now())""", userId, name, email, level, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
