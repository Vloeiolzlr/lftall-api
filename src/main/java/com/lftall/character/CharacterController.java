package com.lftall.character;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;

/**
 * GET /api/characters?game=오버워치 2 (또는 OW2) → [{ id, name, nameEn }] (#163).
 * 로그인 없이 (GET /api/** 허용). 선수 프로필 「주요 요원 · 영웅 · 챔피언」 고르는 칩 목록, 지운 건 빠짐
 */
@RestController
public class CharacterController {

	/** 캐릭터 한 개 — 프로필 · 목록 응답의 characters 와 같은 모양. deleted 는 관리자 화면에서만 (아니면 빠짐) */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record GameCharacter(String id, String name, String nameEn, Boolean deleted) {

		static GameCharacter of(CharacterRepository.Row r) {
			return new GameCharacter(r.slug(), r.nameKo(), r.nameEn(), null);
		}
	}

	private final CharacterRepository characters;

	public CharacterController(CharacterRepository characters) {
		this.characters = characters;
	}

	@GetMapping("/api/characters")
	public List<GameCharacter> list(@RequestParam(required = false) String game) {
		String code = Game.parse(game).orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
				"VALIDATION_FAILED", "게임(game)을 확인해 주세요")).name();
		return characters.active(code).stream().map(GameCharacter::of).toList();
	}

}
