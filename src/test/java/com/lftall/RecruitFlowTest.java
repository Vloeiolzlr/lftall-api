package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.clan.RecruitCloseJob;

import jakarta.servlet.http.Cookie;

// 4-4 통합 테스트: 운영진이 임시저장 → 게시 → 목록 · 상세 (보는 사람별) → 선수가 모집 글로 가입 신청 · 취소 →
// 클랜장이 승인 (클랜원 + 관심 게임 팀 명단) → 마감일 지나면 자동 마감 → 새 글 · 삭제.
// 클랜원 · 남 · 구단 · 형식 · 두 번째 게시 · 마감 글 수정 · 디스코드 미연결 · 이미 클랜원은 거절
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RecruitFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	RecruitCloseJob closeJob;

	@Test
	void 모집_글_쓰기_신청_승인_자동_마감() throws Exception {
		Cookie leader = signupPlayer("recruit-leader@lftall.gg", "RecruitLeader");
		String clanId = approvedClan(leader, "Recruit Clan", "RCC", "1129384756102937001");
		Cookie staff = signupPlayer("recruit-staff@lftall.gg", "RecruitStaff");
		addMember(clanId, "recruit-staff@lftall.gg", "STAFF");
		Cookie player = signupPlayer("recruit-player@lftall.gg", "RecruitPlayer");
		linkDiscord("recruit-player@lftall.gg");

		// 내 클랜 역할 · 글쓰기 머리말
		mvc.perform(get("/api/clans/me/role")).andExpect(jsonPath("$.role").doesNotExist());
		mvc.perform(get("/api/clans/me/role").cookie(staff)).andExpect(jsonPath("$.role").value("STAFF"));
		mvc.perform(get("/api/clans/me/role").cookie(player)).andExpect(jsonPath("$.role").doesNotExist());
		mvc.perform(get("/api/clans/me/brief").cookie(staff))
				.andExpect(jsonPath("$.clanId").value(clanId))
				.andExpect(jsonPath("$.tag").value("RCC"))
				.andExpect(jsonPath("$.teams[0].game").value("오버워치 2"))
				.andExpect(jsonPath("$.teams[0].league").value("배치 중"))
				.andExpect(jsonPath("$.teams[0].logo").value("/games/ow2.png"))
				.andExpect(jsonPath("$.teams[1].game").value("발로란트"));

		// 운영진이 임시저장 (제목 짧아도 됨) → 목록엔 없음, 남에겐 404
		String id = JsonPath.read(save(staff, clanId, null, form("Hi", "DRAFT", null)).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.recruitId");
		assertThat(listed(clanId)).isZero();
		mvc.perform(get("/api/recruits/" + id).cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/recruits/" + id).cookie(leader)).andExpect(jsonPath("$.owner").value(true));

		// 게시 (14일 뒤 마감)
		String closes = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(14).toString();
		save(staff, clanId, id, form("Busan clan recruiting members", "OPEN", closes)).andExpect(status().isOk())
				.andExpect(jsonPath("$.recruitId").value(id));
		assertThat(listed(clanId)).isEqualTo(1);
		mvc.perform(get("/api/recruits").param("q", "RCC"))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].recruitId").value(id))
				.andExpect(jsonPath("$[0].tag").value("RCC"))
				.andExpect(jsonPath("$[0].games[0]").value("오버워치 2"))
				.andExpect(jsonPath("$[0].servers[0]").value("KR"))
				.andExpect(jsonPath("$[0].activities[0]").value("내전"))
				.andExpect(jsonPath("$[0].conditions[0]").value("voice"))
				.andExpect(jsonPath("$[0].closesAt").value(closes))
				.andExpect(jsonPath("$[0].postedAt").value(endsWith("Z")));
		mvc.perform(get("/api/recruits").param("game", "VAL").param("act", "내전").param("cond", "voice")
				.param("q", "busan")).andExpect(jsonPath("$[0].recruitId").value(id));
		mvc.perform(get("/api/recruits?game=LOL&q=RCC")).andExpect(jsonPath("$.length()").value(0));
		mvc.perform(get("/api/recruits?cond=adult&q=RCC")).andExpect(jsonPath("$.length()").value(0));
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.recruiting.postingId").value(id));

		// 상세: 남은 조회수 +1 · joinCount 없음, 운영진은 owner
		mvc.perform(get("/api/recruits/" + id).cookie(player))
				.andExpect(jsonPath("$.owner").value(false))
				.andExpect(jsonPath("$.joinCount").doesNotExist())
				.andExpect(jsonPath("$.imageUrl").doesNotExist())
				.andExpect(jsonPath("$.views").value(1))
				.andExpect(jsonPath("$.members").value(2))
				.andExpect(jsonPath("$.teams[0].record.w").value(0))
				.andExpect(jsonPath("$.myRequestPending").value(false));

		// 모집 글로 가입 신청 → 대기 표시 · 중복 409 → 취소 → 다시 신청
		join(player, id, """
				{"interestGames":["오버워치 2"],"message":"Tue Thu nights ok"}""").andExpect(status().isNoContent());
		mvc.perform(get("/api/recruits/" + id).cookie(player)).andExpect(jsonPath("$.myRequestPending").value(true));
		join(player, id, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("JOIN_REQUEST_PENDING"));
		mvc.perform(delete("/api/recruits/" + id + "/join").cookie(player)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/recruits/" + id + "/join").cookie(player)).andExpect(status().isNotFound());
		join(player, id, """
				{"interestGames":["OW2"],"message":"Tue Thu nights ok"}""").andExpect(status().isNoContent());

		// 운영진: joinCount · 관리 화면 신청 목록 (game 없음, 디스코드 보임) · 관리 탭
		mvc.perform(get("/api/recruits/" + id).cookie(staff))
				.andExpect(jsonPath("$.owner").value(true))
				.andExpect(jsonPath("$.joinCount").value(1))
				.andExpect(jsonPath("$.views").value(2));
		mvc.perform(get("/api/clans/me/manage").cookie(leader))
				.andExpect(jsonPath("$.requests.length()").value(1))
				.andExpect(jsonPath("$.requests[0].game").doesNotExist())
				.andExpect(jsonPath("$.requests[0].discord").value("recruit-player"));
		mvc.perform(get("/api/clans/" + clanId + "/recruits?status=ALL").cookie(staff))
				.andExpect(jsonPath("$[0].recruitId").value(id))
				.andExpect(jsonPath("$[0].status").value("OPEN"))
				.andExpect(jsonPath("$[0].joinCount").value(1))
				.andExpect(jsonPath("$[0].at").value(endsWith("Z")));

		// 두 번째 게시는 409, 임시저장은 됨
		save(leader, clanId, null, form("Second recruit post", "OPEN", null)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RECRUIT_ALREADY_OPEN"));
		save(leader, clanId, null, form("Second recruit post", "DRAFT", null)).andExpect(status().isCreated());

		// 승인 → 클랜원 + 오버워치 팀 명단
		String reqId = JsonPath.read(mvc.perform(get("/api/clans/me/manage").cookie(leader)).andReturn().getResponse()
				.getContentAsString(), "$.requests[0].requestId");
		mvc.perform(post("/api/clans/" + clanId + "/join-requests/" + reqId + "/approve").cookie(leader))
				.andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM clan_team_members tm JOIN users u ON u.id = tm.user_id
				WHERE u.email = 'recruit-player@lftall.gg' AND tm.clan_id = ?::uuid AND tm.game = 'OW2'""",
				Integer.class, clanId)).isEqualTo(1);
		mvc.perform(get("/api/clans/me/role").cookie(player)).andExpect(jsonPath("$.role").value("MEMBER"));
		join(player, id, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_CLAN_MEMBER"));

		// 마감일이 지나면 목록에서 빠지고 작업이 CLOSED 로 → 수정 409 · 신청 409 · 새 글 게시 가능
		jdbc.update("UPDATE clan_recruits SET closes_at = now() - interval '1 minute' WHERE id = ?::uuid", id);
		assertThat(listed(clanId)).isZero();
		closeJob.run();
		assertThat(jdbc.queryForObject("SELECT status FROM clan_recruits WHERE id = ?::uuid", String.class, id))
			.isEqualTo("CLOSED");
		save(staff, clanId, id, form("Busan clan recruiting members", "OPEN", null)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RECRUIT_CLOSED"));
		Cookie late = signupPlayer("recruit-late@lftall.gg", "RecruitLate");
		linkDiscord("recruit-late@lftall.gg");
		join(late, id, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RECRUIT_CLOSED"));
		String next = JsonPath.read(save(staff, clanId, null, form("Always recruiting members", "OPEN", null))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		mvc.perform(get("/api/recruits?q=RCC")).andExpect(jsonPath("$[0].closesAt").isEmpty());

		// 먼저 마감 · 삭제 (대기 신청 CLOSED, 지운 글은 404)
		join(late, next, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isNoContent());
		mvc.perform(post("/api/clans/" + clanId + "/recruits/" + next + "/close").cookie(staff))
				.andExpect(status().isNoContent());
		mvc.perform(post("/api/clans/" + clanId + "/recruits/" + next + "/close").cookie(staff))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECRUIT_NOT_OPEN"));
		mvc.perform(delete("/api/clans/" + clanId + "/recruits/" + next).cookie(staff))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/recruits/" + next).cookie(staff)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT status FROM requests WHERE recruit_id = ?::uuid", String.class, next))
			.isEqualTo("CLOSED");
		mvc.perform(get("/api/clans/" + clanId + "/recruits?status=CLOSED").cookie(staff))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].recruitId").value(id));
	}

	@Test
	void 모집_글_거절() throws Exception {
		Cookie leader = signupPlayer("recruit-deny-leader@lftall.gg", "RecruitDenyLeader");
		String clanId = approvedClan(leader, "Recruit Deny Clan", "RDC", "1129384756102937002");
		Cookie member = signupPlayer("recruit-deny-member@lftall.gg", "RecruitDenyMember");
		addMember(clanId, "recruit-deny-member@lftall.gg", "MEMBER");
		Cookie stranger = signupPlayer("recruit-deny-stranger@lftall.gg", "RecruitDenyStranger");
		Cookie org = signupOrg("recruit-deny-org@lftall.gg", "Recruit Deny Org");

		// 비로그인 401 · 클랜원 · 남은 403 · 머리말은 클랜장 · 운영진만 (아니면 404)
		mvc.perform(post("/api/clans/" + clanId + "/recruits").contentType(MediaType.APPLICATION_JSON)
				.content(form("Recruit title", "OPEN", null))).andExpect(status().isUnauthorized());
		save(member, clanId, null, form("Recruit title", "OPEN", null)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		save(stranger, clanId, null, form("Recruit title", "OPEN", null)).andExpect(status().isForbidden());
		mvc.perform(get("/api/clans/" + clanId + "/recruits").cookie(member)).andExpect(status().isForbidden());
		mvc.perform(get("/api/clans/me/brief").cookie(member)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clans/me/brief")).andExpect(status().isUnauthorized());

		// 형식: 게시 제목 4자 미만 · 마감일 지난 날 · 32일 뒤 · 모르는 활동 · 조건 · 기타 게임 6개 · 본문 1001자 · status · 남의 이미지
		String today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();
		save(leader, clanId, null, form("Hi", "OPEN", null)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		save(leader, clanId, null, form("Recruit title", "OPEN", "2020-01-01")).andExpect(status().isBadRequest());
		save(leader, clanId, null, form("Recruit title", "OPEN",
				LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(32).toString())).andExpect(status().isBadRequest());
		save(leader, clanId, null, form("Recruit title", "OPEN", today)).andExpect(status().isCreated());
		save(leader, clanId, null, """
				{"title":"Recruit title","activities":["raid"],"status":"DRAFT"}""").andExpect(status().isBadRequest());
		save(leader, clanId, null, """
				{"title":"Recruit title","conditions":["night"],"status":"DRAFT"}""").andExpect(status().isBadRequest());
		save(leader, clanId, null, """
				{"title":"Recruit title","extraGames":["a","b","c","d","e","f"],"status":"DRAFT"}""")
				.andExpect(status().isBadRequest());
		save(leader, clanId, null, """
				{"title":"Recruit title","body":"%s","status":"DRAFT"}""".formatted("a".repeat(1001)))
				.andExpect(status().isBadRequest());
		save(leader, clanId, null, """
				{"title":"Recruit title","body":"%s","status":"DRAFT"}""".formatted("a".repeat(1000)))
				.andExpect(status().isCreated());
		save(leader, clanId, null, """
				{"title":"Recruit title","status":"CLOSED"}""").andExpect(status().isBadRequest());
		save(leader, clanId, null, """
				{"title":"Recruit title","status":"DRAFT","imageUrl":"https://evil.example/a.png",
				 "imageWidth":100,"imageHeight":100}""").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 다른 클랜 글은 이 클랜 경로로 못 고침 (404)
		Cookie leader2 = signupPlayer("recruit-deny-leader2@lftall.gg", "RecruitDenyLeader2");
		String clan2 = approvedClan(leader2, "Recruit Deny Two", "RDT", "1129384756102937003");
		String other = JsonPath.read(save(leader2, clan2, null, form("Other clan post", "OPEN", null))
				.andReturn().getResponse().getContentAsString(), "$.recruitId");
		save(leader, clanId, other, form("Recruit title", "DRAFT", null)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/clans/" + clanId + "/recruits/" + other).cookie(leader))
				.andExpect(status().isNotFound());

		// 가입 신청: 비로그인 401 · 구단 403 · 디스코드 미연결 409 · 클랜에 없는 게임 400 · 한마디 151자 400 · 없는 글 404
		mvc.perform(post("/api/recruits/" + other + "/join").contentType(MediaType.APPLICATION_JSON)
				.content("{\"interestGames\":[],\"message\":\"\"}")).andExpect(status().isUnauthorized());
		join(org, other, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_PLAYER"));
		join(stranger, other, "{\"interestGames\":[],\"message\":\"\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_NOT_LINKED"));
		linkDiscord("recruit-deny-stranger@lftall.gg");
		join(stranger, other, "{\"interestGames\":[\"LOL\"],\"message\":\"\"}").andExpect(status().isBadRequest());
		join(stranger, other, "{\"interestGames\":[],\"message\":\"" + "a".repeat(151) + "\"}")
				.andExpect(status().isBadRequest());
		join(stranger, "00000000-0000-0000-0000-000000000000", "{\"interestGames\":[],\"message\":\"\"}")
				.andExpect(status().isNotFound());

		// 심사 중 클랜에는 글을 못 씀 (404)
		Cookie pendingLeader = signupPlayer("recruit-deny-pending@lftall.gg", "RecruitDenyPending");
		String pendingClan = JsonPath.read(createClan(pendingLeader, "Recruit Pending", "RPD", "1129384756102937004")
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		save(pendingLeader, pendingClan, null, form("Recruit title", "DRAFT", null)).andExpect(status().isNotFound());
	}

	// #114 사진 0~5장: 순서대로 저장 · 보기, 옛 imageUrl 3칸 = 첫 사진, 6장 · 같은 사진 두 번 · 남의 업로드는 400
	@Test
	void 모집_글_사진_여러_장() throws Exception {
		Cookie leader = signupPlayer("recruit-image-leader@lftall.gg", "RecruitImageLeader");
		String clanId = approvedClan(leader, "Recruit Image Clan", "RIC", "1129384756102937005");
		Cookie stranger = signupPlayer("recruit-image-stranger@lftall.gg", "RecruitImageStranger");
		var urls = new ArrayList<String>();
		for (int i = 0; i < 6; i++) {
			urls.add(upload(leader));
		}

		// 5장 게시 → 상세에 올린 순서대로, 옛 3칸은 첫 사진
		String id = JsonPath.read(save(leader, clanId, null, withImages(urls.subList(0, 5)))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		mvc.perform(get("/api/recruits/" + id).cookie(stranger))
				.andExpect(jsonPath("$.images.length()").value(5))
				.andExpect(jsonPath("$.images[0].url").value(urls.get(0)))
				.andExpect(jsonPath("$.images[4].url").value(urls.get(4)))
				.andExpect(jsonPath("$.images[4].width").value(800))
				.andExpect(jsonPath("$.images[4].height").value(450))
				.andExpect(jsonPath("$.imageUrl").value(urls.get(0)))
				.andExpect(jsonPath("$.imageWidth").value(800));
		assertThat(jdbc.queryForObject("SELECT image_url FROM clan_recruits WHERE id = ?::uuid", String.class, id))
			.isEqualTo(urls.get(0));

		// 순서 바꾸고 2장만 남기기
		save(leader, clanId, id, withImages(List.of(urls.get(2), urls.get(0)))).andExpect(status().isOk());
		mvc.perform(get("/api/recruits/" + id).cookie(leader))
				.andExpect(jsonPath("$.images.length()").value(2))
				.andExpect(jsonPath("$.images[0].url").value(urls.get(2)))
				.andExpect(jsonPath("$.imageUrl").value(urls.get(2)));

		// 6장 · 같은 사진 두 번 · 크기 없음 · 남이 올린 사진 → 400
		save(leader, clanId, id, withImages(urls)).andExpect(status().isBadRequest());
		save(leader, clanId, id, withImages(List.of(urls.get(1), urls.get(1)))).andExpect(status().isBadRequest());
		save(leader, clanId, id, form("Image clan recruiting", "OPEN", null).replace("\"status\"",
				"\"images\":[{\"url\":\"" + urls.get(1) + "\"}],\"status\"")).andExpect(status().isBadRequest());
		save(leader, clanId, id, withImages(List.of(upload(stranger)))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 옛 웹 화면: images 없이 imageUrl 한 장 → images 1장
		save(leader, clanId, id, form("Image clan recruiting", "OPEN", null).replace("\"status\"",
				"\"imageUrl\":\"" + urls.get(3) + "\",\"imageWidth\":10,\"imageHeight\":20,\"status\""))
				.andExpect(status().isOk());
		mvc.perform(get("/api/recruits/" + id).cookie(leader))
				.andExpect(jsonPath("$.images.length()").value(1))
				.andExpect(jsonPath("$.images[0].url").value(urls.get(3)))
				.andExpect(jsonPath("$.images[0].height").value(20));

		// 사진 빼기 → images [] · 옛 3칸 없음
		save(leader, clanId, id, withImages(List.of())).andExpect(status().isOk());
		mvc.perform(get("/api/recruits/" + id).cookie(leader))
				.andExpect(jsonPath("$.images.length()").value(0))
				.andExpect(jsonPath("$.imageUrl").doesNotExist());
	}

	// ─────────── 도우미 ───────────

	/** 게시 폼 + 사진 (모두 800 × 450) */
	private static String withImages(List<String> urls) {
		String images = urls.stream()
			.map(u -> "{\"url\":\"" + u + "\",\"width\":800,\"height\":450}")
			.collect(Collectors.joining(","));
		return form("Image clan recruiting", "OPEN", null).replace("\"status\"",
				"\"images\":[" + images + "],\"status\"");
	}

	/** 홍보 사진 올리기 (RECRUIT_IMAGE) → 주소 */
	private String upload(Cookie who) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "recruit.png", "image/png", out.toByteArray()))
				.param("purpose", "RECRUIT_IMAGE").cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	private static String form(String title, String status, String closesAt) {
		return """
				{"title":"%s","extraGames":["PUBG"],"activities":["내전","클랜대전"],"conditions":["voice"],
				 "body":"Weekly scrims on Tue and Thu.","close":"%s","closesAt":%s,"status":"%s"}"""
			.formatted(title, closesAt == null ? "ALWAYS" : "14", closesAt == null ? "null" : "\"" + closesAt + "\"",
					status);
	}

	private ResultActions save(Cookie who, String clanId, String recruitId, String body) throws Exception {
		var req = recruitId == null ? post("/api/clans/" + clanId + "/recruits")
				: patch("/api/clans/" + clanId + "/recruits/" + recruitId);
		return mvc.perform(req.cookie(who).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** 목록에 보이는 이 클랜 글 수 (다른 테스트 글과 섞이므로) */
	private int listed(String clanId) throws Exception {
		List<?> rows = JsonPath.read(mvc.perform(get("/api/recruits")).andReturn().getResponse()
				.getContentAsString(), "$[?(@.clanId == '" + clanId + "')]");
		return rows.size();
	}

	private ResultActions join(Cookie who, String recruitId, String body) throws Exception {
		return mvc.perform(post("/api/recruits/" + recruitId + "/join").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** 클랜 등록 → SQL 로 승인 (관리자 심사는 6단계). 오버워치 · 발로란트 팀 */
	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(createClan(leader, name, tag, serverId).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		return clanId;
	}

	private ResultActions createClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		return mvc.perform(post("/api/clans").cookie(leader).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
				 "intro":"recruit test","discordServerId":"%s"}""".formatted(name, tag, serverId)));
	}

	/** 클랜원 넣기 (가입 승인 흐름은 4-2 테스트에서 — 여기선 SQL 로) */
	private void addMember(String clanId, String email, String role) {
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role)
				SELECT ?::uuid, id, ? FROM users WHERE email = ?""", clanId, role, email);
	}

	/** 디스코드 연결 (POST /api/me/discord 는 아직 없음 — SQL 로) */
	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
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
