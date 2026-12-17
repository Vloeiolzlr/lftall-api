package com.lftall.clan;

import static com.lftall.common.Forms.max;
import static com.lftall.common.Forms.need;
import static com.lftall.common.error.ApiException.invalid;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.ClanDtos.ManagedClanForm;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.common.error.ApiException;

/**
 * 운영자가 대신 만든 미가입 클랜 (#112, 관리자만 — 권한 확인은 admin.ManagedController). 클랜장 · 디스코드 확인 없이
 * 바로 목록에 보임 (managed: true), 게임 팀은 MANAGED, 가입은 externalJoinUrl 로만. 태그는 찜하지 않음
 */
@Service
public class ManagedClanService {

	private final ClanRepository clans;
	private final ClanService profiles;
	private final ClanForms forms;

	public ManagedClanService(ClanRepository clans, ClanService profiles, ClanForms forms) {
		this.clans = clans;
		this.profiles = profiles;
		this.forms = forms;
	}

	/** 대신 만든 클랜 전부 (최근 만든 순) — 비로그인 시점의 프로필 */
	@Transactional(readOnly = true)
	public List<ClanProfile> managedList() {
		return clans.findManaged().stream().map(c -> profiles.get(c.id().toString(), null)).toList();
	}

	/** 대신 만든 클랜 만들기 → clanId. 클랜 등록 폼과 같은 검사 (이름 · 태그 · 소개 · 게임 팀) + 가입 링크 · 로고 */
	@Transactional
	public String managedCreate(ManagedClanForm f, UUID adminUserId) {
		ManagedClanForm v = managedForm(f);
		UUID id = clans.insertManagedClan(v.tag(), v.name(), v.intro(), v.externalJoinUrl(),
				forms.logo(v.logoUrl(), null, adminUserId));
		clans.replaceManagedTeams(id, ClanForms.gameServers(v.divisions()));
		return id.toString();
	}

	/** 대신 만든 클랜 고치기 (보낸 값으로 통째로, 로고만 안 보내면 그대로). 일반 클랜이면 404 */
	@Transactional
	public ClanProfile managedUpdate(UUID clanId, ManagedClanForm f, UUID adminUserId) {
		ClanRow c = clans.findById(clanId).filter(ClanRow::managed).orElseThrow(ApiException::notFound);
		ManagedClanForm v = managedForm(f);
		clans.updateManagedClan(c.id(), v.tag(), v.name(), v.intro(), v.externalJoinUrl(),
				forms.logo(v.logoUrl(), c.logoUrl(), adminUserId));
		clans.replaceManagedTeams(c.id(), ClanForms.gameServers(v.divisions()));
		return profiles.get(c.id().toString(), null);
	}

	/** 대신 만든 클랜 폼 검사 · 정리 (게임 · 서버는 코드로) */
	private static ManagedClanForm managedForm(ManagedClanForm f) {
		if (f == null) {
			throw invalid("클랜 정보를 보내 주세요");
		}
		String name = need(f.name(), 30, "클랜 이름(name)");
		String tag = ClanForms.tag(f.tag());
		String intro = max(f.intro(), 500, "intro");
		String url = need(f.externalJoinUrl(), 500, "가입 링크(externalJoinUrl)");
		if (!url.matches("(?i)^https?://\\S+$")) {
			throw invalid("가입 링크(externalJoinUrl)는 http(s) 주소여야 합니다 (디스코드 초대 · 카카오톡 오픈채팅 등)");
		}
		return new ManagedClanForm(name, tag, intro == null ? "" : intro, ClanForms.divisions(f.divisions()), url, f.logoUrl());
	}

}
