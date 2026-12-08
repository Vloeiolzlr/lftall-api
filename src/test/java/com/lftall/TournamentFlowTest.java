package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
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
import com.lftall.admin.Totp;
import com.lftall.upload.FileStorage;

import jakarta.servlet.http.Cookie;

// #146 대회 게시판: 등록(승인 대기, 관리자 알림) → 승인(공개 · 등록자 알림) → 수정(수정됨 / 링크 바뀌면 다시 대기) ·
// 반려(사유 필수 · 고치면 다시 대기) · 숨김 · 삭제(최고관리자만) · 취소 · 배지 · 마감 뒤로 · 하루 10건 · 주최자 역할 변경 409
// #148 이미지 3장(순서 · 첫 장 대표) · 상금 · 참가 조건 서식 · #150 제보하기 · 같은 원문 승인 막기
// #165 주관 · 후원(선택) · 올린 사람 이름(주최자 등록 글만)
@SpringBootTest(properties = "lftall.test.db=tournament")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class TournamentFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	FileStorage storage;

	@Test
	void 선수가_올리면_승인_뒤에_제보로_공개되고_링크를_바꾸면_다시_대기() throws Exception {
		Cookie op = admin("tn-op1@lftall.gg", "민지", "OPERATOR");
		Cookie player = signup("tn-p1@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerOne\"");
		Cookie other = signup("tn-p1b@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerTwo\"");
		String pid = userId("tn-p1@lftall.gg");

		// 로그인 필요 · 잘못된 값 400
		mvc.perform(post("/api/tournaments").contentType(MediaType.APPLICATION_JSON).content(form("A컵", "OW2", null,
				"https://a.example/cup", null, days(7)))).andExpect(status().isUnauthorized());
		create(player, form("B컵", "OW2", null, "http://a.example/cup", null, days(7)))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		create(player, form("B컵", "ETC", null, "https://a.example/cup", null, days(7)))
				.andExpect(status().isBadRequest());
		create(player, form("B컵", "OW2", null, "https://a.example/cup", null, days(-1)))
				.andExpect(status().isBadRequest());

		String id = id(create(player, form("TnCup 1", "OW2", null, "https://a.example/cup", null, days(7)))
				.andExpect(status().isCreated()));

		// 승인 전: 목록 X · 남은 404 · 본인은 PENDING · 관리자 배지 1 · 관리자 알림
		mvc.perform(get("/api/tournaments?game=OW2")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/tournaments/" + id).cookie(other)).andExpect(status().isNotFound());
		mvc.perform(get("/api/tournaments/" + id).cookie(player)).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.mine").value(true));
		mvc.perform(get("/api/admin/counts").cookie(op)).andExpect(jsonPath("$.tournaments").value(reviewCount()));
		assertThat(reviewCount()).isPositive();
		assertThat(lastTitle(userId("tn-op1@lftall.gg"))).isEqualTo("새 대회 글 · 「TnCup 1」");

		// 비관리자는 관리자 API 404
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(player))
				.andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/tournaments").cookie(player)).andExpect(status().isNotFound());

		// 승인 → 목록에 제보 배지 · 등록자 알림 · 처리 기록 · 디스코드 공지 대상
		mvc.perform(get("/api/admin/tournaments?status=PENDING").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$[?(@.id == '" + id + "')].poster.role").value("PLAYER"));
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_APPROVED"));
		mvc.perform(get("/api/tournaments?game=OW2")).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].badge").value("REPORT"))
				.andExpect(jsonPath("$.content[0].closed").value(false));
		mvc.perform(get("/api/tournaments/" + id)).andExpect(status().isOk())
				.andExpect(jsonPath("$.sourceUrl").value("https://a.example/cup"))
				.andExpect(jsonPath("$.status").doesNotExist());
		assertThat(lastTitle(pid)).isEqualTo("「TnCup 1」 대회 글이 승인됐어요");
		assertThat(jdbc.queryForObject("SELECT action FROM audit_log WHERE target_id = ?", String.class, id))
				.isEqualTo("승인");
		assertThat(jdbc.queryForObject("SELECT first_approved_at IS NOT NULL FROM tournaments WHERE id = ?::uuid",
				Boolean.class, id)).isTrue();

		// 남의 글 수정 404 · 본문만 고치면 바로 반영 + 수정됨 → 관리자 확인
		update(other, id, form("TnCup 1", "OW2", null, "https://a.example/cup", null, days(7)))
				.andExpect(status().isNotFound());
		update(player, id, form("TnCup 1 (본선)", "OW2", null, "https://a.example/cup", null, days(7)))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments?game=OW2")).andExpect(jsonPath("$.content[0].title").value("TnCup 1 (본선)"));
		mvc.perform(get("/api/admin/tournaments?status=EDITED").cookie(op)).andExpect(jsonPath("$[?(@.id == '" + id + "')].title").value("TnCup 1 (본선)"));
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/counts").cookie(op)).andExpect(jsonPath("$.tournaments").value(reviewCount()));
		assertThat(jdbc.queryForObject("SELECT edited_at IS NULL FROM tournaments WHERE id = ?::uuid", Boolean.class, id))
				.isTrue();

		// 신청 링크를 바꾸면 다시 승인 대기 → 목록에서 빠짐
		update(player, id, form("TnCup 1 (본선)", "OW2", null, "https://a.example/cup", "https://forms.example/x",
				days(7))).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments?game=OW2")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/tournaments/me").cookie(player)).andExpect(jsonPath("$[0].status").value("PENDING"));

		// 숨김 → 목록 X · 해제 · 삭제는 최고관리자만
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		reason(post("/api/admin/tournaments/" + id + "/hide"), op, "허위 정보").andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments?game=OW2")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/tournaments/" + id).cookie(other)).andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/tournaments/" + id + "/unhide").cookie(op)).andExpect(status().isNoContent());
		reason(delete("/api/admin/tournaments/" + id), op, "중복 글").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("SUPER_ONLY"));
		Cookie sup = admin("tn-super@lftall.gg", "서연", "SUPER");
		reason(delete("/api/admin/tournaments/" + id), sup, "중복 글").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM tournaments WHERE id = ?::uuid", Long.class, id))
				.isZero();
		assertThat(lastTitle(pid)).isEqualTo("「TnCup 1 (본선)」 대회 글이 삭제됐어요");
	}

	@Test
	void 반려는_사유가_필요하고_고치면_다시_승인_대기() throws Exception {
		Cookie op = admin("tn-op2@lftall.gg", "준호", "OPERATOR");
		Cookie org = signup("tn-o2@lftall.gg", "\"role\":\"ORG\",\"orgName\":\"TnOrgTwo\",\"gameTitles\":[\"VAL\"]");
		String id = id(create(org, form("TnCup 2", "ETC", "\"gameName\":\"배그\",", "https://b.example/cup", null,
				days(3))).andExpect(status().isCreated()));

		reason(post("/api/admin/tournaments/" + id + "/reject"), op, " ").andExpect(status().isBadRequest());
		reason(post("/api/admin/tournaments/" + id + "/reject"), op, "원문 링크가 열리지 않아요")
				.andExpect(status().isNoContent());
		reason(post("/api/admin/tournaments/" + id + "/reject"), op, "또").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_PENDING"));
		mvc.perform(get("/api/tournaments/me").cookie(org)).andExpect(jsonPath("$[0].status").value("REJECTED"))
				.andExpect(jsonPath("$[0].rejectReason").value("원문 링크가 열리지 않아요"))
				.andExpect(jsonPath("$[0].game").value("ETC")).andExpect(jsonPath("$[0].gameName").value("배그"));
		assertThat(lastTitle(userId("tn-o2@lftall.gg"))).isEqualTo("「TnCup 2」 대회 글이 반려됐어요");

		update(org, id, form("TnCup 2", "ETC", "\"gameName\":\"배그\",", "https://b.example/cup2", null, days(3)))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/me").cookie(org)).andExpect(jsonPath("$[0].status").value("PENDING"))
				.andExpect(jsonPath("$[0].rejectReason").doesNotExist());

		// 취소 표시 → 승인되어도 마감으로
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(post("/api/tournaments/" + id + "/cancel").cookie(org)).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + id)).andExpect(jsonPath("$.canceled").value(true))
				.andExpect(jsonPath("$.closed").value(true));
		mvc.perform(get("/api/tournaments?excludeClosed=true")).andExpect(jsonPath("$.totalElements").value(0));
	}

	@Test
	void 주최자_글은_주최자_등록이고_마감은_뒤로_하루_10건_역할_변경_409() throws Exception {
		Cookie op = admin("tn-op3@lftall.gg", "하늘", "OPERATOR");
		Cookie host = signup("tn-h3@lftall.gg", "\"role\":\"HOST\",\"hostName\":\"TnHost\"");
		String hid = userId("tn-h3@lftall.gg");

		String soon = id(create(host, form("TnSoon", "LOL", null, "https://c.example/1", null, days(2))));
		String later = id(create(host, form("TnLater", "LOL", null, "https://c.example/2", null, days(9))));
		String past = id(create(host, form("TnPast", "LOL", null, "https://c.example/3", null, days(1))));
		for (String id : List.of(soon, later, past)) {
			mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		}
		jdbc.update("UPDATE tournaments SET signup_ends_at = now() - interval '1 hour' WHERE id = ?::uuid", past);

		// 모집 중(마감 가까운 순) → 마감
		mvc.perform(get("/api/tournaments?badge=HOST&game=LOL")).andExpect(jsonPath("$.totalElements").value(3))
				.andExpect(jsonPath("$.content[0].title").value("TnSoon"))
				.andExpect(jsonPath("$.content[1].title").value("TnLater"))
				.andExpect(jsonPath("$.content[2].title").value("TnPast"))
				.andExpect(jsonPath("$.content[2].closed").value(true))
				.andExpect(jsonPath("$.content[0].badge").value("HOST"));
		mvc.perform(get("/api/tournaments?excludeClosed=true&badge=HOST&game=LOL")).andExpect(jsonPath("$.totalElements").value(2));
		mvc.perform(get("/api/tournaments?badge=REPORT&game=LOL")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/tournaments?badge=NOPE")).andExpect(status().isBadRequest());

		// 하루 10건 (이미 3건)
		for (int i = 0; i < 7; i++) {
			create(host, form("TnMore " + i, "LOL", null, "https://c.example/m" + i, null, days(5)))
					.andExpect(status().isCreated());
		}
		create(host, form("TnTooMany", "LOL", null, "https://c.example/x", null, days(5)))
				.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_TOURNAMENTS"));

		// 대회 글이 있는 주최자는 역할 변경 409
		mvc.perform(post("/api/admin/members/" + hid + "/role").cookie(op).contentType(MediaType.APPLICATION_JSON)
				.content("{\"role\":\"PLAYER\",\"reason\":\"잘못 가입\"}")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ROLE_HAS_ACTIVITY"))
				.andExpect(jsonPath("$.message").value("주최자 활동이 있어 바꿀 수 없어요: 대회 글 10건"));
	}

	@Test
	void 이미지는_3장까지_순서대로이고_상금_참가_조건은_서식() throws Exception {
		Cookie op = admin("tn-op4@lftall.gg", "도윤", "OPERATOR");
		Cookie player = signup("tn-p4@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerFour\"");
		signup("tn-p4b@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerFive\"");
		String a = upload("tn-p4@lftall.gg");
		String b = upload("tn-p4@lftall.gg");
		String c = upload("tn-p4@lftall.gg");
		String d = upload("tn-p4@lftall.gg");
		String notMine = upload("tn-p4b@lftall.gg");

		// 4장 · 남의 파일 · 보이는 글자 301자 상금은 400
		create(player, form("TnImg", "VAL", images(a, b, c, d), "https://d.example/cup", null, days(4)))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		create(player, form("TnImg", "VAL", images(a, notMine), "https://d.example/cup", null, days(4)))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		create(player, form("TnImg", "VAL", "\"prize\":\"<p>" + "가".repeat(301) + "</p>\",", "https://d.example/cup",
				null, days(4))).andExpect(status().isBadRequest());

		// 3장 (c → a → b 순서) + 서식 상금 · 참가 조건 (script 는 지움)
		String rich = "\"prize\":\"<p><strong>총상금</strong> 100만 원</p><p>기념품</p>\","
				+ "\"conditions\":\"<ul><li>다이아 이하</li></ul><script>x</script>\",";
		String id = id(create(player, form("TnImg", "VAL", rich + images(c, a, b), "https://d.example/cup", null,
				days(4))).andExpect(status().isCreated()));
		String detail = mvc.perform(get("/api/tournaments/" + id).cookie(player)).andExpect(status().isOk())
				.andExpect(jsonPath("$.images.length()").value(3))
				.andExpect(jsonPath("$.images[0]").value(c)).andExpect(jsonPath("$.images[1]").value(a))
				.andExpect(jsonPath("$.images[2]").value(b)).andExpect(jsonPath("$.posterUrl").value(c))
				.andReturn().getResponse().getContentAsString();
		assertThat((String) JsonPath.read(detail, "$.prize")).contains("<strong>총상금</strong>");
		assertThat((String) JsonPath.read(detail, "$.conditions")).contains("<li>다이아 이하</li>").doesNotContain("script");
		assertThat(jdbc.queryForObject("SELECT poster_url FROM tournaments WHERE id = ?::uuid", String.class, id))
				.isEqualTo(c);

		// 순서만 바꾸고 한 장 빼기 → 그대로 저장, 대표도 바뀜
		update(player, id, form("TnImg", "VAL", rich + images(b, c), "https://d.example/cup", null, days(4)))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + id).cookie(player)).andExpect(jsonPath("$.images.length()").value(2))
				.andExpect(jsonPath("$.images[0]").value(b)).andExpect(jsonPath("$.posterUrl").value(b));

		// 승인 → 목록 카드: 첫 장 · 서식 뺀 상금, 관리자 목록에도 images
		mvc.perform(post("/api/admin/tournaments/" + id + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments?game=VAL")).andExpect(jsonPath("$.content[0].posterUrl").value(b))
				.andExpect(jsonPath("$.content[0].images[1]").value(c))
				.andExpect(jsonPath("$.content[0].prize").value("총상금 100만 원\n기념품"));
		mvc.perform(get("/api/admin/tournaments?status=APPROVED").cookie(op))
				.andExpect(jsonPath("$[?(@.id == '" + id + "')].images[0]").value(b));

		// 옛 웹 화면: posterUrl 한 장만 보내면 그 한 장
		update(player, id, form("TnImg", "VAL", "\"posterUrl\":\"" + a + "\",", "https://d.example/cup", null,
				days(4))).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + id).cookie(player)).andExpect(jsonPath("$.images.length()").value(1))
				.andExpect(jsonPath("$.images[0]").value(a)).andExpect(jsonPath("$.prize").doesNotExist());

		// 다른 테스트의 "마감 제외 0건" 이 깨지지 않게 취소
		mvc.perform(post("/api/tournaments/" + id + "/cancel").cookie(player)).andExpect(status().isNoContent());
	}

	@Test
	void 링크만_제보하면_관리자가_그_제보로_글을_쓰고_같은_원문은_두_번_승인_안_됨() throws Exception {
		Cookie op = admin("tn-op5@lftall.gg", "가온", "OPERATOR");
		Cookie player = signup("tn-p5@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerSix\"");
		Cookie other = signup("tn-p5b@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPlayerSeven\"");
		String pid = userId("tn-p5@lftall.gg");

		// 제보: 로그인 필요 · https 만 · 메모 200자
		mvc.perform(post("/api/tournaments/tips").contentType(MediaType.APPLICATION_JSON)
				.content("{\"sourceUrl\":\"https://e.example/cup\"}")).andExpect(status().isUnauthorized());
		tip(player, "{\"sourceUrl\":\"http://e.example/cup\"}").andExpect(status().isBadRequest());
		tip(player, "{\"sourceUrl\":\"https://e.example/cup\",\"memo\":\"" + "가".repeat(201) + "\"}")
				.andExpect(status().isBadRequest());
		String tipId = id(tip(player, "{\"sourceUrl\":\"https://e.example/cup/\",\"game\":\"LOL\",\"memo\":\"디코에서 봤어요\"}")
				.andExpect(status().isCreated()));
		String tip2 = id(tip(other, "{\"sourceUrl\":\"https://E.example/cup\"}").andExpect(status().isCreated()));

		// 내 제보 · 관리자 목록 · 배지 · 관리자 DM
		mvc.perform(get("/api/tournaments/tips/me").cookie(player)).andExpect(jsonPath("$[0].status").value("OPEN"))
				.andExpect(jsonPath("$[0].game").value("LOL")).andExpect(jsonPath("$[0].memo").value("디코에서 봤어요"));
		mvc.perform(get("/api/admin/tournament-tips?status=OPEN").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/tournament-tips?status=OPEN").cookie(op))
				.andExpect(jsonPath("$[?(@.id == '" + tipId + "')].reporter.role").value("PLAYER"));
		mvc.perform(get("/api/admin/counts").cookie(op)).andExpect(jsonPath("$.tournaments").value(reviewCount()));
		assertThat(lastTitle(userId("tn-op5@lftall.gg"))).isEqualTo("새 대회 공유 · 「e.example」");

		// 회원은 tipId 못 씀 · 관리자가 제보로 글 쓰기 → 바로 공개 · 제보 USED · 제보자 알림
		create(player, form("TnTip", "LOL", "\"tipId\":\"" + tipId + "\",", "https://e.example/cup", null, days(6)))
				.andExpect(status().isBadRequest());
		String tid = id(create(op, form("TnTip", "LOL", "\"tipId\":\"" + tipId + "\",", "https://e.example/cup", null,
				days(6))).andExpect(status().isCreated()));
		mvc.perform(get("/api/tournaments/" + tid)).andExpect(status().isOk()).andExpect(jsonPath("$.badge").value("REPORT"));
		mvc.perform(get("/api/tournaments/tips/me").cookie(player)).andExpect(jsonPath("$[0].status").value("USED"))
				.andExpect(jsonPath("$[0].tournamentId").value(tid));
		assertThat(lastTitle(pid)).isEqualTo("공유해 주신 대회가 올라갔어요");
		create(op, form("TnTip", "LOL", "\"tipId\":\"" + tipId + "\",", "https://f.example/cup", null, days(6)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TIP_NOT_OPEN"));

		// 남은 제보는 같은 원문 → 관리자 목록에 duplicateOf, 닫기 (사유 필수 · 제보자 알림 · 다시 닫기 409)
		mvc.perform(get("/api/admin/tournament-tips?status=OPEN").cookie(op))
				.andExpect(jsonPath("$[?(@.id == '" + tip2 + "')].duplicateOf").value(tid));
		reason(post("/api/admin/tournament-tips/" + tip2 + "/close"), op, " ").andExpect(status().isBadRequest());
		reason(post("/api/admin/tournament-tips/" + tip2 + "/close"), op, "이미 올라간 대회예요")
				.andExpect(status().isNoContent());
		reason(post("/api/admin/tournament-tips/" + tip2 + "/close"), op, "또").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("TIP_NOT_OPEN"));
		assertThat(lastTitle(userId("tn-p5b@lftall.gg"))).isEqualTo("공유해 주신 대회는 올리지 않기로 했어요");

		// 회원이 같은 원문으로 올리는 건 되지만 승인은 409, 관리자가 같은 원문으로 올려도 409
		String dup = id(create(other, form("TnTip 또", "LOL", null, "https://e.example/CUP/", null, days(6)))
				.andExpect(status().isCreated()));
		mvc.perform(post("/api/admin/tournaments/" + dup + "/approve").cookie(op)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DUPLICATE_SOURCE"));
		create(op, form("TnTip 관리자", "LOL", null, "https://e.example/cup", null, days(6)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_SOURCE"));

		// 다른 테스트의 "마감 제외 0건" · 순서가 깨지지 않게: 공개 글은 숨기고, 남은 대기 글은 반려
		reason(post("/api/admin/tournaments/" + tid + "/hide"), op, "테스트 정리").andExpect(status().isNoContent());
		reason(post("/api/admin/tournaments/" + dup + "/reject"), op, "중복").andExpect(status().isNoContent());
	}

	@Test
	void 주관_후원은_선택이고_주최자_글만_올린_사람_이름이_보임() throws Exception {
		Cookie op = admin("tn-op6@lftall.gg", "가람", "OPERATOR");
		Cookie host = signup("tn-h6@lftall.gg", "\"role\":\"HOST\",\"hostName\":\"TnAsher\"");
		Cookie player = signup("tn-p6@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"TnPosterSix\"");

		// 주관 · 후원 넣어 올림 (앞뒤 공백 정리) → 상세에 따로 + 올린 사람 이름
		String hid = id(create(host, form("TnOrg", "OW2",
				"\"organizerName\":\"  e스포츠 협회 \",\"sponsorName\":\"A사, B사\",", "https://o.example/1", null,
				days(5))).andExpect(status().isCreated()));
		mvc.perform(post("/api/admin/tournaments/" + hid + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + hid)).andExpect(status().isOk())
				.andExpect(jsonPath("$.hostName").value("주최팀"))
				.andExpect(jsonPath("$.organizerName").value("e스포츠 협회"))
				.andExpect(jsonPath("$.sponsorName").value("A사, B사"))
				.andExpect(jsonPath("$.posterName").value("TnAsher"));
		mvc.perform(get("/api/admin/tournaments?status=APPROVED").cookie(op))
				.andExpect(jsonPath("$[?(@.id=='" + hid + "')].organizerName").value("e스포츠 협회"));

		// 주관 지우기 → 응답에서 빠짐, 승인 뒤 수정이라 「수정됨」 (다시 대기 아님)
		update(host, hid, form("TnOrg", "OW2", "\"organizerName\":\" \",", "https://o.example/1", null, days(5)))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + hid)).andExpect(status().isOk())
				.andExpect(jsonPath("$.organizerName").doesNotExist())
				.andExpect(jsonPath("$.sponsorName").doesNotExist());
		assertThat(jdbc.queryForObject("SELECT status FROM tournaments WHERE id = ?::uuid", String.class, hid))
				.isEqualTo("APPROVED");
		assertThat(jdbc.queryForObject("SELECT edited_at IS NOT NULL FROM tournaments WHERE id = ?::uuid",
				Boolean.class, hid)).isTrue();

		// 길이 초과 400 (주관 50 · 후원 100)
		create(host, form("TnLong", "OW2", "\"organizerName\":\"" + "가".repeat(51) + "\",", "https://o.example/2",
				null, days(5))).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		create(host, form("TnLong", "OW2", "\"sponsorName\":\"" + "가".repeat(101) + "\",", "https://o.example/3",
				null, days(5))).andExpect(status().isBadRequest());

		// 선수(제보 배지) 글은 올린 사람 이름 없음
		String pid = id(create(player, form("TnReport", "OW2", null, "https://o.example/4", null, days(5))));
		mvc.perform(post("/api/admin/tournaments/" + pid + "/approve").cookie(op)).andExpect(status().isNoContent());
		mvc.perform(get("/api/tournaments/" + pid)).andExpect(jsonPath("$.badge").value("REPORT"))
				.andExpect(jsonPath("$.posterName").doesNotExist());
	}

	// ─────────── 도우미 ───────────

	private ResultActions tip(Cookie who, String body) throws Exception {
		return mvc.perform(post("/api/tournaments/tips").cookie(who).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** "\"images\":[...]," */
	private static String images(String... urls) {
		return "\"images\":[" + String.join(",", java.util.Arrays.stream(urls).map(u -> "\"" + u + "\"").toList())
				+ "],";
	}

	/** 그 회원이 올린 TOURNAMENT_POSTER 공개 업로드 → 공개 주소 */
	private String upload(String email) {
		String key = "public/tn-" + UUID.randomUUID() + ".png";
		jdbc.update("""
				INSERT INTO uploads (owner_user_id, purpose, storage_key, content_type, size_bytes)
				SELECT id, 'TOURNAMENT_POSTER', ?, 'image/png', 100 FROM users WHERE email = ?""", key, email);
		return storage.publicUrl(key);
	}

	private static Instant days(int n) {
		return Instant.now().plus(Duration.ofDays(n));
	}

	/** 필수 칸 + extra(예: "\"gameName\":\"배그\",") */
	private static String form(String title, String game, String extra, String sourceUrl, String signupUrl,
			Instant signupEndsAt) {
		return """
				{"title":"%s","game":"%s",%s"hostName":"주최팀","sourceUrl":"%s",%s"signupEndsAt":"%s","body":"<p>안내</p>"}
				""".formatted(title, game, extra == null ? "" : extra, sourceUrl,
				signupUrl == null ? "" : "\"signupUrl\":\"" + signupUrl + "\",", signupEndsAt);
	}

	private ResultActions create(Cookie who, String body) throws Exception {
		return mvc.perform(post("/api/tournaments").cookie(who).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions update(Cookie who, String id, String body) throws Exception {
		return mvc.perform(patch("/api/tournaments/" + id).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	private ResultActions reason(
			org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, Cookie who, String reason)
			throws Exception {
		return mvc.perform(req.cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"reason\":\"" + reason + "\"}"));
	}

	private static String id(ResultActions r) throws Exception {
		return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
	}

	/** 관리자 배지 기대값 — 다른 테스트 글도 같은 DB 에 있어서 직접 셈 */
	private long reviewCount() {
		return jdbc.queryForObject("""
				SELECT (SELECT count(*) FROM tournaments WHERE status = 'PENDING' OR edited_at IS NOT NULL)
				     + (SELECT count(*) FROM tournament_tips WHERE status = 'OPEN')""", Long.class);
	}

	private String lastTitle(String userId) {
		return jdbc.queryForObject("""
				SELECT title FROM notifications WHERE user_id = ?::uuid ORDER BY created_at DESC, id DESC LIMIT 1""",
				String.class, userId);
	}

	private String userId(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email).toString();
	}

	private Cookie signup(String email, String fields) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23",%s,"agreedToTerms":true}
				""".formatted(email, fields)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	/** 2단계 인증을 등록한 관리자(level OPERATOR · SUPER)를 넣고 로그인 → 관리자 세션 쿠키 */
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

}
