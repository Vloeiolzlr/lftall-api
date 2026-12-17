package com.lftall.site;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.common.error.ApiException;

/**
 * 관리자 「방문 흐름」 집계 (#173). 원본 site_pageviews (90일) + 지난 날 합계 site_page_daily.
 * - 방문 = 같은 tab 에서 30분 안에 이어진 화면들. 30분 넘게 조용하면 새 방문
 * - 로그인 · 언어 거르기는 방문의 첫 화면 기준 (가입하면서 로그인돼도 비로그인 방문으로 셈)
 * - 화면 표(pages)는 원본 + 합계, 들어온 곳 · 퍼널은 원본(최근 90일)만 → rawFrom 으로 알려 줌
 * - 화면 열기가 하나도 없는 방문(LEAVE · 이벤트만)은 방문으로 안 셈
 * 세션 시간 · 사람 수 (#189): engagement 는 원본(rawFrom~to, 거르기 적용), months 는 최근 12개월 (거르기 없음)
 */
@Service
public class VisitFlowService {

	static final ZoneId OFFICE = VisitService.OFFICE;

	/** 원본을 남겨 두는 날 수 (VisitPurgeJob 이 이보다 오래된 원본을 합계로 옮김) */
	public static final int RAW_DAYS = 90;

	/** 한 번에 볼 수 있는 최대 기간 */
	static final int MAX_RANGE_DAYS = 400;

	static final int TOP_PAGES = 50;
	static final int TOP_REFERRERS = 20;

	/** 화면 한 줄. 이탈률 = exits / views 는 웹이 계산 */
	public record PageRow(String path, long views, long entries, long exits, long bounces) {
	}

	/** host = null 이면 바로 들어옴 (주소 입력 · 즐겨찾기 · 앱 안 링크 등) */
	public record RefRow(String host, long visits) {
	}

	/** 가입: 전체 방문 → 가입 화면(/signup, /signup/social)까지 온 방문 → 가입 완료한 방문 */
	public record SignupFunnel(long visits, long signupPage, long done) {
	}

	/** 지원: 공고 상세를 본 방문 → 지원 창을 연 방문 → 지원 완료한 방문 */
	public record ApplyFunnel(long postingPage, long opened, long done) {
	}

	/**
	 * 세션 시간 · 사람 수 (#189). 비율은 웹이 계산 (방문당 시간 = durationSec / visits, 사용자당 조회 = visitorViews / visitors,
	 * 사용자당 시간 = visitorDurationSec / visitors, 재방문률 = returning / visitors)
	 * @param visits             방문 수 (ID 없는 방문 포함)
	 * @param views              화면 열기 수
	 * @param durationSec        방문 시간 합 (초). 방문 시간 = 그 방문의 첫 기록 ~ 마지막 기록 (LEAVE 포함)
	 * @param visitors           순 방문자 (ID 있는 사람)
	 * @param returning          그중 기간 안 첫 방문일 전에 (최근 90일) 온 적 있는 사람
	 * @param visitorViews       ID 있는 방문의 화면 열기 수
	 * @param visitorDurationSec ID 있는 방문의 시간 합 (초)
	 */
	public record Engagement(long visits, long views, long durationSec, long visitors, long returning,
			long visitorViews, long visitorDurationSec) {
	}

	/** 한 달 숫자. month = 그 달 1일 (한국 날짜). 이번 달은 실시간 */
	public record MonthRow(LocalDate month, long visitors, long returning, long visits, long views,
			long durationSec) {
	}

	/** months 에 담는 달 수 (이번 달 포함) */
	static final int MONTHS = 12;

	/**
	 * @param from     시작 날짜 (한국 날짜, 포함)
	 * @param to       끝 날짜 (포함)
	 * @param rawFrom  들어온 곳 · 퍼널이 다루는 첫 날짜 (from 이 90일보다 오래되면 from 보다 늦음)
	 * @param visits   방문 수
	 * @param views    화면 열기 수
	 * @param bounces  화면 하나만 보고 나간 방문 수
	 * @param pages    화면 TOP 50 (views 많은 순)
	 * @param engagement 세션 시간 · 사람 수 (rawFrom~to)
	 * @param months   최근 12개월 (새 달부터, 거르기 없음, 기록 없는 달은 빠짐)
	 */
	public record VisitFlow(LocalDate from, LocalDate to, LocalDate rawFrom, long visits, long views, long bounces,
			List<PageRow> pages, List<RefRow> referrers, SignupFunnel signup, ApplyFunnel apply,
			Engagement engagement, List<MonthRow> months) {
	}

	private final VisitFlowRepository flows;

	public VisitFlowService(VisitFlowRepository flows) {
		this.flows = flows;
	}

	/** loggedIn · locale 이 null 이면 거르지 않음 */
	public VisitFlow flow(LocalDate from, LocalDate to, Boolean loggedIn, String locale) {
		LocalDate today = LocalDate.now(OFFICE);
		LocalDate f = from == null ? today.minusDays(6) : from;
		LocalDate t = to == null ? today : to;
		if (t.isBefore(f) || f.plusDays(MAX_RANGE_DAYS).isBefore(t)) {
			throw invalid("기간은 하루 이상, " + MAX_RANGE_DAYS + "일 이하로 골라 주세요");
		}
		if (locale != null && !locale.equals("ko") && !locale.equals("en")) {
			throw invalid("locale 은 ko · en 중 하나입니다");
		}
		LocalDate rawFrom = f.isBefore(today.minusDays(RAW_DAYS - 1)) ? today.minusDays(RAW_DAYS - 1) : f;

		// 화면 표: 원본 + 지난 날 합계
		List<PageRow> all = flows.pages(f, t, loggedIn, locale);
		long visits = all.stream().mapToLong(PageRow::entries).sum();
		long views = all.stream().mapToLong(PageRow::views).sum();
		long bounces = all.stream().mapToLong(PageRow::bounces).sum();
		List<PageRow> pages = all.stream()
				.sorted(Comparator.comparingLong(PageRow::views).reversed().thenComparing(PageRow::path))
				.limit(TOP_PAGES)
				.toList();

		// 들어온 곳 · 퍼널: 원본만
		List<RefRow> referrers = flows.referrers(rawFrom, t, loggedIn, locale, TOP_REFERRERS);
		var funnel = flows.funnel(rawFrom, t, loggedIn, locale);

		return new VisitFlow(f, t, rawFrom, visits, views, bounces, pages, referrers,
				new SignupFunnel(funnel.visits(), funnel.signupPage(), funnel.signupDone()),
				new ApplyFunnel(funnel.postingPage(), funnel.applyOpened(), funnel.applyDone()),
				flows.engagement(rawFrom, t, loggedIn, locale), months(today));
	}

	/** 한 달 전체 (거르기 없음) */
	private MonthRow month(LocalDate first) {
		LocalDate last = first.plusMonths(1).minusDays(1);
		Engagement e = flows.engagement(first, last, null, null);
		return new MonthRow(first, e.visitors(), e.returning(), e.visits(), e.views(), e.durationSec());
	}

	/** 이번 달은 실시간 + 지난 11개월은 저장된 숫자 */
	private List<MonthRow> months(LocalDate today) {
		LocalDate thisMonth = today.withDayOfMonth(1);
		List<MonthRow> out = new ArrayList<>();
		out.add(month(thisMonth));
		out.addAll(flows.savedMonths(thisMonth.minusMonths(MONTHS - 1), thisMonth));
		return out;
	}

	/** 지난 달 숫자를 저장 (VisitPurgeJob, 원본이 지워지기 전에). 이미 있으면 그대로. 저장했으면 true */
	public boolean saveLastMonth() {
		LocalDate first = LocalDate.now(OFFICE).withDayOfMonth(1).minusMonths(1);
		if (flows.monthSaved(first)) {
			return false;
		}
		MonthRow m = month(first);
		return flows.insertMonth(m);
	}

	/**
	 * 90일 지난 원본을 날짜(한국) · 화면 · 언어 · 로그인별 합계로 옮기고 지움 (VisitPurgeJob, #173). [옮긴 합계 줄, 지운 원본 줄]
	 * 방문의 언어 · 로그인은 첫 화면 기준 (flow 와 같음). 이미 있는 합계 줄에는 더함
	 */
	@Transactional
	public int[] rollup() {
		Instant cutoff = LocalDate.now(OFFICE).minusDays(RAW_DAYS - 1).atStartOfDay(OFFICE).toInstant();
		return flows.rollup(cutoff);
	}

}
