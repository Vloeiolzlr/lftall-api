package com.lftall.clan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitDtos.RecruitImage;
import com.lftall.clan.RecruitRepository.RecruitData;
import com.lftall.common.error.ApiException;
import com.lftall.upload.FileStorage;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;
import com.lftall.upload.UploadRepository;

import tools.jackson.databind.json.JsonMapper;

/** 클랜원 모집 글 폼 검사 (#219) — 저장소 · 파일 저장소는 가짜(mock)라 DB 없이 돎 */
class RecruitFormsTest {

	private static final String FILES = "https://files.test/lftall-public/";
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final UUID WRITER = UUID.randomUUID();

	private RecruitRepository recruits;
	private RecruitForms forms;
	private UploadRepository uploads;

	@BeforeEach
	void setUp() {
		recruits = mock(RecruitRepository.class);
		when(recruits.userTimezone(any())).thenReturn("Asia/Seoul");
		FileStorage storage = mock(FileStorage.class);
		when(storage.publicUrl("")).thenReturn(FILES);
		JsonMapper json = JsonMapper.builder().build();
		uploads = mock(UploadRepository.class);
		forms = new RecruitForms(recruits, new RecruitViews(recruits, mock(ClanRepository.class), json),
				new OwnedUploads(uploads, storage), json);
	}

	private static RecruitForm form(String status, String title, List<String> extraGames, List<String> activities,
			String closesAt, List<RecruitImage> images) {
		return new RecruitForm(title, extraGames, activities, List.of(), "<p>같이 해요</p>", null, closesAt, images, null,
				null, null, status);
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
	void 게시는_제목_4자_이상_임시저장은_길이만() {
		assertThat(code(() -> forms.data(form("OPEN", "짧음", null, null, null, null), WRITER, null)))
			.isEqualTo("VALIDATION_FAILED");
		RecruitData draft = forms.data(form("DRAFT", "짧음", null, null, null, null), WRITER, null);
		assertThat(draft.status()).isEqualTo(RecruitStatus.DRAFT);
		assertThat(code(() -> forms.data(form("CLOSED", "클랜원 모집합니다", null, null, null, null), WRITER, null)))
			.isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 기타_게임은_5개_20자까지_활동은_정해진_값만_겹치면_한_번() {
		RecruitData d = forms.data(form("OPEN", "클랜원 모집합니다", List.of(" 배그 ", "배그"), List.of("내전", "친목", "내전"),
				null, null), WRITER, null);
		assertThat(d.extraGames()).containsExactly("배그");
		assertThat(d.activities()).containsExactly("내전", "친목");

		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", List.of("a", "b", "c", "d", "e", "f"), null, null,
				null), WRITER, null))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, List.of("랭크"), null, null), WRITER, null)))
			.isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 마감일은_오늘부터_31일_뒤까지_글쓴이_시간대로_그날_끝까지() {
		LocalDate today = LocalDate.now(SEOUL);
		RecruitData d = forms.data(form("OPEN", "클랜원 모집합니다", null, null, today.plusDays(31).toString(), null),
				WRITER, null);
		assertThat(d.closesTz()).isEqualTo("Asia/Seoul");
		assertThat(d.closesAt()).isEqualTo(today.plusDays(32).atStartOfDay(SEOUL).toInstant());

		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, today.plusDays(32).toString(), null),
				WRITER, null))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, today.minusDays(1).toString(), null),
				WRITER, null))).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 사진은_5장까지_크기_필수_겹치면_안_되고_직접_올린_것만() {
		when(uploads.ownsPublic(WRITER, UploadPurpose.RECRUIT_IMAGE, "recruit/a.png")).thenReturn(true);
		RecruitImage a = new RecruitImage(FILES + "recruit/a.png", 800, 600);
		RecruitData d = forms.data(form("OPEN", "클랜원 모집합니다", null, null, null, List.of(a)), WRITER, null);
		assertThat(d.first()).isEqualTo(a);
		assertThat(d.imagesJson()).contains("recruit/a.png");

		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, null, List.of(a, a)), WRITER, null)))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, null,
				List.of(new RecruitImage(FILES + "recruit/a.png", null, 600))), WRITER, null))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, null,
				List.of(new RecruitImage("https://evil.test/x.png", 10, 10))), WRITER, null))).isEqualTo("INVALID_UPLOAD");
		List<RecruitImage> six = List.of(a, a, a, a, a, a);
		assertThat(code(() -> forms.data(form("OPEN", "클랜원 모집합니다", null, null, null, six), WRITER, null)))
			.isEqualTo("VALIDATION_FAILED");
	}

}
