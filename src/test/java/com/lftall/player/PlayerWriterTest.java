package com.lftall.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;
import com.lftall.upload.FileStorage;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;
import com.lftall.upload.UploadRepository;

import tools.jackson.databind.json.JsonMapper;

/** 선수 프로필 저장 규칙 (#219) — 저장소 · 파일 저장소 · 번역은 가짜(mock)라 DB 없이 돎 */
class PlayerWriterTest {

	private static final String FILES = "https://files.test/lftall-public/";

	private final JsonMapper json = JsonMapper.builder().build();
	private PlayerRepository players;
	private TranslationService translations;
	private PlayerWriter writer;
	private UploadRepository uploads;

	@BeforeEach
	void setUp() {
		players = mock(PlayerRepository.class);
		translations = mock(TranslationService.class);
		FileStorage storage = mock(FileStorage.class);
		when(storage.publicUrl("")).thenReturn(FILES);
		uploads = mock(UploadRepository.class);
		writer = new PlayerWriter(players, mock(PlayerCharacters.class), new OwnedUploads(uploads, storage), translations);
	}

	private PlayerPatch patch(String body) {
		return json.readValue(body, PlayerPatch.class);
	}

	/** 저장된 적 있는 빈 선수 프로필 */
	private static PlayerData player() {
		PlayerData p = new PlayerData();
		p.id = UUID.randomUUID();
		p.userId = UUID.randomUUID();
		p.nickname = "Old";
		p.roles = new ArrayList<>(List.of("PLAYER"));
		p.subTiers = new ArrayList<>();
		p.teamHistory = new ArrayList<>();
		p.awards = new ArrayList<>();
		p.links = new ArrayList<>();
		return p;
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
	void 보낸_칸만_바꾸고_빈_글자는_지운다() {
		PlayerData p = player();
		p.realName = "홍길동";
		p.career = "예전 경력";

		writer.save(p, patch("{\"nickname\": \"  New \", \"career\": \"\"}"), p.userId);

		assertThat(p.nickname).isEqualTo("New");
		assertThat(p.realName).isEqualTo("홍길동");
		assertThat(p.career).isNull();
		verify(players).update(p);
		verify(translations).enqueue(Target.PLAYER, p.id);
	}

	@Test
	void 닉네임은_비울_수_없고_겹치면_409() {
		PlayerData p = player();
		assertThat(code(() -> writer.save(p, patch("{\"nickname\": \" \"}"), p.userId))).isEqualTo("VALIDATION_FAILED");

		when(players.nicknameTaken("Faker", p.id)).thenReturn(true);
		assertThat(code(() -> writer.save(p, patch("{\"nickname\": \"Faker\"}"), p.userId))).isEqualTo("NICKNAME_TAKEN");
		verify(players, never()).update(any());
	}

	@Test
	void 게임_지역은_표시값도_받아서_코드로_저장() {
		PlayerData p = player();
		writer.save(p, patch("{\"gameTitle\": \"OW2\", \"region\": \"KR\", \"level\": \"PRO\"}"), p.userId);
		assertThat(p.game).isEqualTo("OW2");
		assertThat(p.region).isEqualTo("KR");

		assertThat(code(() -> writer.save(p, patch("{\"level\": \"SEMI\"}"), p.userId))).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 목록_칸은_필수값과_주소_형식을_본다() {
		PlayerData p = player();
		assertThat(code(() -> writer.save(p, patch("{\"links\": [{\"kind\": \"yt\", \"label\": \"채널\", \"url\": \"javascript:x\"}]}"),
				p.userId))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> writer.save(p, patch("{\"teamHistory\": [{\"teamName\": \"\", \"period\": \"2024\"}]}"),
				p.userId))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> writer.save(p, patch("{\"roles\": [\"COACH\"]}"), p.userId))).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 사진은_직접_올린_파일만_관리자는_지우기만() {
		PlayerData p = player();
		String mine = FILES + "avatar/a.png";
		when(uploads.ownsPublic(p.userId, UploadPurpose.AVATAR, "avatar/a.png")).thenReturn(true);

		writer.save(p, patch("{\"avatarUrl\": \"" + mine + "\"}"), p.userId);
		assertThat(p.avatarUrl).isEqualTo(mine);

		assertThat(code(() -> writer.save(p, patch("{\"avatarUrl\": \"https://evil.test/x.png\"}"), p.userId)))
			.isEqualTo("INVALID_UPLOAD");
		assertThat(code(() -> writer.save(p, patch("{\"avatarUrl\": \"" + FILES + "avatar/b.png\"}"), null)))
			.isEqualTo("ADMIN_IMAGE_DELETE_ONLY");

		writer.save(p, patch("{\"avatarUrl\": null}"), null); // 지우기는 관리자도 됨
		assertThat(p.avatarUrl).isNull();
	}

	@Test
	void 대신_등록_프로필은_14세_미만이면_UNDER_14() {
		PlayerData p = player();
		p.managed = true;
		int thisYear = Year.now(ZoneOffset.UTC).getValue();
		assertThat(code(() -> writer.save(p, patch("{\"birthYear\": " + (thisYear - 10) + "}"), null)))
			.isEqualTo("UNDER_14");

		PlayerData member = player(); // 회원 본인 프로필은 나이 검사 없음
		writer.save(member, patch("{\"birthYear\": " + (thisYear - 10) + "}"), member.userId);
		assertThat(member.birthYear).isEqualTo(thisYear - 10);
	}

	@Test
	void 목록에_나오는_조건이_다_차면_listed() {
		PlayerData p = player();
		writer.save(p, patch("{\"gameTitle\": \"OW2\", \"region\": \"KR\", \"level\": \"AMATEUR\"}"), p.userId);
		assertThat(p.listed).isFalse(); // 포지션 · 티어 없음

		writer.save(p, patch("{\"position\": \"탱커\", \"currentTier\": \"다이아\"}"), p.userId);
		assertThat(p.listed).isTrue();
	}

	@Test
	void 가능_포지션은_구분자를_맞추고_주_포지션과_겹치면_뺀다() {
		assertThat(PlayerWriter.subPositions("탱커", "딜러, 탱커·서포터 · 딜러")).isEqualTo("딜러 · 서포터");
		assertThat(PlayerWriter.subPositions("탱커", " 탱커 ")).isNull();
		assertThat(PlayerWriter.subPositions("탱커", null)).isNull();
	}

	@Test
	void 랭크_점수는_점수_받는_티어만_서버는_게임별_값만() {
		PlayerData p = player();
		p.game = "VAL";
		p.currentTier = "불멸";
		p.rankPoints = 120;
		p.rankServer = "AP";
		PlayerWriter.rank(p);
		assertThat(p.rankPoints).isEqualTo(120);

		p.currentTier = "다이아";
		PlayerWriter.rank(p);
		assertThat(p.rankPoints).isNull();

		p.rankServer = "OTHER";
		assertThat(code(() -> PlayerWriter.rank(p))).isEqualTo("VALIDATION_FAILED");

		p.game = "OW2";
		PlayerWriter.rank(p);
		assertThat(p.rankServer).isNull();
	}

	@Test
	void 동시에_같은_닉네임이면_DB_유일_제약도_409() {
		PlayerData p = player();
		doThrow(new DuplicateKeyException("dup")).when(players).update(p);
		assertThat(code(() -> writer.save(p, patch("{\"nickname\": \"Same\"}"), p.userId))).isEqualTo("NICKNAME_TAKEN");
		verify(translations, never()).enqueue(eq(Target.PLAYER), any());
	}

	@Test
	void 캐릭터를_안_보내도_게임이_바뀌면_비운다() {
		PlayerData p = player();
		p.game = "OW2";
		p.characters = new ArrayList<>(List.of("kiriko"));
		writer.save(p, patch("{\"gameTitle\": \"VAL\"}"), p.userId);
		assertThat(p.characters).isEmpty();
		verify(uploads, never()).ownsPublic(any(), any(), anyString());
	}

}
