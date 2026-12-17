package com.lftall.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerDtos.TeamHistoryEntry;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

/** PATCH 칸 세 가지 상태 · 안의 값 검사 (#205) — 스프링 · DB 없이 도는 단위 테스트 */
class PatchTest {

	private final JsonMapper json = JsonMapper.builder().build();
	private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

	private PlayerPatch read(String body) {
		return json.readValue(body, PlayerPatch.class);
	}

	@Test
	void 안_보낸_칸은_null_이고_null_을_보내면_빈_Patch() {
		PlayerPatch p = read("{\"realName\": null}");
		assertThat(p.nickname()).isNull();
		assertThat(Patch.sent(p.realName())).isTrue();
		assertThat(p.realName().value()).isNull();
	}

	@Test
	void 보낸_값은_선언한_타입으로_읽힌다() {
		PlayerPatch p = read("""
				{"nickname": "Faker", "birthYear": 1996, "roles": ["PLAYER"],
				 "teamHistory": [{"teamName": "T1", "period": "2013 - 현재"}], "openToOffers": false}
				""");
		assertThat(p.nickname().value()).isEqualTo("Faker");
		assertThat(p.birthYear().value()).isEqualTo(1996);
		assertThat(p.roles().value()).containsExactly("PLAYER");
		assertThat(p.teamHistory().value()).containsExactly(new TeamHistoryEntry("T1", "2013 - 현재", null, null, null));
		assertThat(p.openToOffers().value()).isFalse();
	}

	@Test
	void 프로필의_다른_칸은_보내도_무시된다() {
		PlayerPatch p = read("{\"playerId\": \"x\", \"views\": 10, \"clan\": {\"tag\": \"A\"}, \"nickname\": \"a\"}");
		assertThat(p.nickname().value()).isEqualTo("a");
	}

	@Test
	void ifSent_는_보낸_칸만_적용한다() {
		PlayerPatch p = read("{\"realName\": null}");
		StringBuilder log = new StringBuilder();
		Patch.ifSent(p.nickname(), v -> log.append("nickname "));
		Patch.ifSent(p.realName(), v -> log.append("realName=").append(v));
		assertThat(log).hasToString("realName=null");
	}

	@Test
	void Patch_안의_값도_검사한다() {
		PlayerPatch p = read("{\"nickname\": \"" + "a".repeat(31) + "\", \"rankPoints\": 10000, \"links\": "
				+ "[" + String.join(",", java.util.Collections.nCopies(31, "{}")) + "]}");
		Set<ConstraintViolation<PlayerPatch>> v = validator.validate(p);
		assertThat(v).extracting(c -> c.getPropertyPath().toString().split("\\.")[0])
				.containsExactlyInAnyOrder("nickname", "rankPoints", "links");
	}

	@Test
	void 숫자_칸에_글자를_보내면_읽기_실패() {
		assertThatThrownBy(() -> read("{\"rankPoints\": \"812\"}")).isInstanceOf(MismatchedInputException.class);
		assertThatThrownBy(() -> read("{\"openToOffers\": \"yes\"}")).isInstanceOf(MismatchedInputException.class);
	}

	@Test
	void 지우는_값_null_은_검사를_통과한다() {
		PlayerPatch p = read("{\"nickname\": null, \"rankPoints\": null}");
		assertThat(validator.validate(p)).isEmpty();
		assertThat(List.of(p.nickname().value() == null, p.rankPoints().value() == null)).containsOnly(true);
	}

}
