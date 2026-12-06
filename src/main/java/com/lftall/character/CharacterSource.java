package com.lftall.character;

import java.util.List;

import com.lftall.common.Codes.Game;

/**
 * 게임별 공식 캐릭터 목록을 밖에서 받아 오는 곳 (#163). 운영 = HttpCharacterSource, 테스트는 고정 목록으로 바꿔 끼움.
 * 못 받아 오면 예외 (그 게임만 건너뛰고 #api-에러 알림)
 */
public interface CharacterSource {

	/** slug = 영어 소문자 · 숫자 · '-' ("kiriko", "kay-o"), 이름은 화면에 보이는 그대로 */
	record Fetched(String slug, String nameKo, String nameEn) {
	}

	List<Fetched> fetch(Game game);

}
