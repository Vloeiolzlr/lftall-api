## 무엇을
<!-- 한두 줄. 예) 회원 Entity · 로그인 API -->

Closes #

## 바뀐 것
- 
- 

## 확인한 방법
- [ ] `./gradlew test` 통과
- [ ] `./gradlew bootRun` 후 curl 로 확인
```bash
# 예) curl -i -X POST localhost:8080/api/auth/login -H "Content-Type: application/json" -d '{"email":"a@b.c","password":"x"}'
```

## 문서 · 프론트
- [ ] 응답 모양이 API.md · src/lib 타입과 같다 (다르면 아래에 적기)
- [ ] PROGRESS.md 갱신
- [ ] DB 가 바뀌었으면 새 Flyway 파일 (기존 V 파일은 고치지 않음)

## 리뷰 때 볼 것
<!-- 걱정되는 부분 · 정하지 못한 것 -->
