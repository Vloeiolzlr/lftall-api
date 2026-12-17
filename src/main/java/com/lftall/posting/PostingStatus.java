package com.lftall.posting;

/** 구단 공고 상태 (postings.status). 마감일이 지나면 읽을 때 CLOSED. 이름이 DB · API 값 그대로 (#211) */
public enum PostingStatus {

	OPEN, CLOSED;

}
