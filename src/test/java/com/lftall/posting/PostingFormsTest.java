package com.lftall.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lftall.common.error.ApiException;
import com.lftall.posting.PostingDtos.Block;
import com.lftall.posting.PostingDtos.ManagedExtra;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingRepository.PostingData;
import com.lftall.upload.FileStorage;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;
import com.lftall.upload.UploadRepository;

import tools.jackson.databind.json.JsonMapper;

/** 공고 폼 검사 (#219) — 저장소 · 파일 저장소는 가짜(mock)라 DB 없이 돎 */
class PostingFormsTest {

	private static final String FILES = "https://files.test/lftall-public/";
	private static final UUID ORG_USER = UUID.randomUUID();

	private PostingRepository postings;
	private PostingForms forms;
	private UploadRepository uploads;

	@BeforeEach
	void setUp() {
		postings = mock(PostingRepository.class);
		when(postings.userTimezone(any())).thenReturn("Asia/Seoul");
		FileStorage storage = mock(FileStorage.class);
		when(storage.publicUrl("")).thenReturn(FILES);
		uploads = mock(UploadRepository.class);
		forms = new PostingForms(postings, new OwnedUploads(uploads, storage), JsonMapper.builder().build());
	}

	/** 통과하는 기본 폼에서 바꿀 칸만 바꿈 */
	private static PostingForm form(String employmentType, String employmentDetail, List<String> positions, String deadline,
			String discord, String email, List<Block> blocks) {
		return new PostingForm("오버워치 탱커 모집", "PRO", "오버워치 2", "PLAYER", null, positions, "all", null,
				employmentType, employmentDetail, "KR", deadline, null, discord, email, blocks, null, null);
	}

	private static PostingForm ok() {
		return form("정규", null, List.of("탱커"), null, "team#1", null, List.of());
	}

	private PostingData fill(PostingForm f, boolean managed) {
		PostingData p = new PostingData();
		forms.fill(p, f, ORG_USER, null, managed);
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
	void 기본_폼은_코드값으로_채워지고_마감일_없으면_상시() {
		PostingData p = fill(ok(), false);
		assertThat(p.game).isEqualTo("OW2");
		assertThat(p.region).isEqualTo("KR");
		assertThat(p.kind).isEqualTo(PostingKind.PLAYER);
		assertThat(p.position).isEqualTo("탱커");
		assertThat(p.requiredTier).isNull(); // "all" = 티어 무관
		assertThat(p.closesAt).isNull();
		assertThat(p.questionsJson).isEqualTo("[]");
	}

	@Test
	void 고용_형태는_정해진_값만_기타는_직접_입력_필수() {
		assertThat(code(() -> fill(form("알바", null, List.of("탱커"), null, "t#1", null, List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> fill(form("기타", " ", List.of("탱커"), null, "t#1", null, List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(fill(form("기타", "주 3회 스크림", List.of("탱커"), null, "t#1", null, List.of()), false).employmentDetail)
			.isEqualTo("주 3회 스크림");
		assertThat(fill(form("계약", "버려짐", List.of("탱커"), null, "t#1", null, List.of()), false).employmentDetail)
			.isNull();
	}

	@Test
	void 연락처는_하나_필수_대신_올린_공고는_없어도_됨() {
		PostingForm none = form("정규", null, List.of("탱커"), null, null, null, List.of());
		assertThat(code(() -> fill(none, false))).isEqualTo("VALIDATION_FAILED");
		assertThat(fill(none, true).contactDiscord).isNull();
		assertThat(code(() -> fill(form("정규", null, List.of("탱커"), null, null, "not-mail", List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 포지션은_겹침_all_을_빼고_10개까지() {
		PostingData p = fill(form("정규", null, List.of("탱커", "all", "딜러", "탱커"), null, "t#1", null, List.of()), false);
		assertThat(p.positions).containsExactly("탱커", "딜러");

		List<String> eleven = IntStream.rangeClosed(1, 11).mapToObj(i -> "P" + i).toList();
		assertThat(code(() -> fill(form("정규", null, eleven, null, "t#1", null, List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> fill(form("정규", null, List.of("all"), null, "t#1", null, List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 마감일은_올린_사람_시간대로_다음날_0시에_닫히고_지난_날은_400() {
		LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(1);
		PostingData p = fill(form("정규", null, List.of("탱커"), tomorrow.toString(), "t#1", null, List.of()), false);
		assertThat(p.deadlineTz).isEqualTo("Asia/Seoul");
		assertThat(p.closesAt).isEqualTo(tomorrow.plusDays(1).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant());

		assertThat(code(() -> fill(form("정규", null, List.of("탱커"), "2020-01-01", "t#1", null, List.of()), false)))
			.isEqualTo("DEADLINE_PASSED");
		assertThat(code(() -> fill(form("정규", null, List.of("탱커"), "12/31", "t#1", null, List.of()), false)))
			.isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 블록은_빈_제목을_버리고_이미지는_직접_올린_것만() {
		when(uploads.ownsPublic(ORG_USER, UploadPurpose.POSTING_IMAGE, "posting/a.png")).thenReturn(true);
		List<Block> blocks = List.of(
				new Block("text", "소개", "<p>안녕하세요</p>", null, null, null),
				new Block("text", " ", "제목 없는 블록", null, null, null),
				new Block("image", "사진", null, null, FILES + "posting/a.png", null));
		PostingData p = fill(form("정규", null, List.of("탱커"), null, "t#1", null, blocks), false);
		assertThat(p.sectionsJson).contains("소개").contains("posting/a.png").doesNotContain("제목 없는 블록");
		assertThat(p.description).isEqualTo("안녕하세요");

		List<Block> stolen = List.of(new Block("image", "사진", null, null, "https://evil.test/x.png", null));
		assertThat(code(() -> fill(form("정규", null, List.of("탱커"), null, "t#1", null, stolen), false)))
			.isEqualTo("INVALID_UPLOAD");
	}

	@Test
	void 대신_올린_공고는_지원_링크_https_mailto_와_허락_메모_필수() {
		PostingData p = new PostingData();
		PostingForms.managed(p, new ManagedExtra("mailto:team@x.gg", "https://x.gg/post", "디코 DM 12-17 허락"));
		assertThat(p.externalApplyUrl).isEqualTo("mailto:team@x.gg");

		assertThat(code(() -> PostingForms.managed(new PostingData(), new ManagedExtra("ftp://x", null, "메모"))))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> PostingForms.managed(new PostingData(), new ManagedExtra("https://x.gg", null, " "))))
			.isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> PostingForms.managed(new PostingData(), null))).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void 레벨_게임_종류는_정해진_값만() {
		assertThat(code(() -> PostingForms.level("SEMI"))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> PostingForms.game("스타"))).isEqualTo("VALIDATION_FAILED");
		assertThat(code(() -> PostingForms.kind("COACH"))).isEqualTo("VALIDATION_FAILED");
		assertThat(PostingForms.kind("STAFF")).isEqualTo(PostingKind.STAFF);
		assertThat(code(() -> fill(new PostingForm("제목", "PRO", "all", null, "탱커", null, null, null, "정규", null, "KR",
				null, null, "t#1", null, null, null, null), false))).isEqualTo("VALIDATION_FAILED");
		verify(uploads, never()).ownsPublic(any(), any(), anyString());
	}

}
