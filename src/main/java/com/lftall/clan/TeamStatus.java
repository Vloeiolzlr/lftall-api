package com.lftall.clan;

/** 클랜 팀 상태 (clan_teams.status). MANAGED = 운영자가 대신 만든 팀. 이름이 DB · API 값 그대로 (#211) */
public enum TeamStatus {

	PENDING, ACTIVE, MANAGED;

}
