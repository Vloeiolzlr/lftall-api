package com.lftall.board;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.board.BoardRepository.ProfileRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.error.ApiException;

import tools.jackson.databind.json.JsonMapper;

/** 대전 게시판 공통 계산 (#219) — 리그 · 승강전 · 프로필 티어. 저장소는 가짜(mock)라 DB 없이 돎 */
class BoardSupportTest {

	private BoardRepository board;
	private BoardSupport support;

	@BeforeEach
	void setUp() {
		board = mock(BoardRepository.class);
		support = new BoardSupport(board, JsonMapper.builder().build());
	}

	private static TeamRow team(String league) {
		return new TeamRow(UUID.randomUUID(), UUID.randomUUID(), "TAG", "클랜", "OW2", "KR", 1000, league);
	}

	private static String code(Runnable r) {
		try {
			r.run();
		}
		catch (ApiException e) {
			return e.code();
		}
		throw new AssertionError("ApiException 이 나와야 함");
	}

	@Test
	void 승강전은_아래_리그_1위와_바로_위_리그_꼴찌_두_리그_10팀_이상() {
		TeamRow ours = team("골드");
		TeamRow author = team("플래티넘");
		when(board.rank(ours)).thenReturn(new int[] { 1, 12 });
		when(board.rank(author)).thenReturn(new int[] { 10, 10 });
		assertThat(support.promo(ours, author, new HashMap<>())).isTrue();

		when(board.rank(author)).thenReturn(new int[] { 9, 10 }); // 꼴찌가 아님
		assertThat(support.promo(ours, author, new HashMap<>())).isFalse();

		when(board.rank(author)).thenReturn(new int[] { 9, 9 }); // 9팀뿐
		assertThat(support.promo(ours, author, new HashMap<>())).isFalse();

		assertThat(support.promo(ours, team("다이아몬드"), new HashMap<>())).isFalse(); // 두 칸 위
		assertThat(support.promo(team(null), author, new HashMap<>())).isFalse(); // 배치 중
	}

	@Test
	void 배치_중인_팀의_게시판_리그는_명단_평균_티어() {
		TeamRow placing = team(null);
		when(board.roster(placing.id())).thenReturn(List.of(List.of("a", "탱커", "다이아몬드 3"),
				List.of("b", "딜러", "다이아몬드 1"), List.of("c", "지원", "다이아몬드 2")));
		assertThat(support.boardLeague(placing)).isEqualTo("다이아몬드");
		assertThat(support.boardLeague(team("마스터"))).isEqualTo("마스터");
	}

	@Test
	void 프로필_티어는_주_포지션_먼저_나머지는_subTiers() {
		ProfileRow p = new ProfileRow("닉", "OW2", "KR", "탱커", "다이아몬드", "2",
				"[{\"position\":\"딜러\",\"tier\":\"플래티넘\"},{\"position\":\"탱커\",\"tier\":\"골드\"}]");
		assertThat(support.profileTiers(p)).containsExactly(Map.entry("탱커", "다이아몬드 2"),
				Map.entry("딜러", "플래티넘"));
		assertThat(support.profileTiers(null)).isEmpty();
	}

	@Test
	void 게시판_서버는_KR_ASIA_NA_만() {
		assertThat(BoardSupport.boardServer("KR")).isEqualTo("KR");
		assertThat(code(() -> BoardSupport.boardServer("EU"))).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 선수_계정만_쓸_수_있고_비로그인은_401() {
		assertThat(code(() -> BoardSupport.requirePlayer(null))).isEqualTo("UNAUTHORIZED");
		AuthSession org = new AuthSession(UUID.randomUUID(), UUID.randomUUID(), User.Role.ORG);
		assertThat(code(() -> BoardSupport.requirePlayer(org))).isEqualTo("NOT_PLAYER");
	}

	@Test
	void 짧은_칸은_1에서_30자() {
		assertThat(BoardSupport.limit("  닉네임 ", "명단")).isEqualTo("닉네임");
		assertThat(code(() -> BoardSupport.limit(" ", "명단"))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> BoardSupport.limit("x".repeat(31), "명단"))).isEqualTo("VALIDATION_FAILED");
	}

}
