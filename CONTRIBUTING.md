# 작업 규칙

## 흐름 (조각 하나마다)
1. **이슈**: `기능` 템플릿으로 만든다 — PROGRESS.md 의 조각 하나 = 이슈 하나
2. **브랜치**: `main` 에서 만든다
   ```bash
   git switch main && git pull
   git switch -c feat/12-auth-login
   ```
3. **커밋**: `git commit` (메시지 틀이 자동으로 열림) — 파일 2~3개 단위로 자주
4. **PR**: push 후 GitHub 에서 PR — 템플릿을 채우고 `Closes #12`
5. **머지**: Squash and merge → 브랜치 삭제 → `git switch main && git pull`

## 이름 규칙
| 무엇 | 형식 | 예 |
|---|---|---|
| 브랜치 | `<타입>/<이슈번호>-<짧은 이름>` | `feat/12-auth-login` · `fix/31-cookie-path` |
| 커밋 | `<타입>(<범위>): <무엇을>` | `feat(auth): 이메일 로그인 API` |
| PR 제목 | 커밋과 같은 형식 | `feat(auth): 이메일 로그인 · 세션 쿠키` |

타입: `feat` · `fix` · `refactor` · `test` · `docs` · `chore` · `db`
범위: 패키지 이름 (`auth` · `player` · `posting` · `org` · `clan` · `war` · `board` · `inbox` · `notification` · `admin` · `upload` · `common`)

## Claude 에게 시킬 때
- 첫 줄에 이슈 번호와 제목: "이슈 #12 feat(auth): 이메일 로그인 API — 파일 2~3개씩"
- 끝나면 "커밋 메시지 · PR 본문 · PROGRESS.md 갱신 내용 줘" — 템플릿 형식으로 받는다

## 라벨
| 라벨 | 색 | 언제 |
|---|---|---|
| 기능 | `#0E8A8A` | 새 API · 기능 (기능 템플릿이 자동으로 붙임) |
| 버그 | `#D73A4A` | 동작이 문서 · 프론트와 다름 (버그 템플릿) |
| 질문 | `#D876E3` | 문서에 없는 정책 (질문 템플릿) |
| DB | `#5319E7` | Flyway 마이그레이션 · 스키마 변경 |
| 문서 | `#0075CA` | PROGRESS.md · README · API 문서 |
| 리팩터링 | `#C5DEF5` | 동작은 그대로, 코드 정리 |
| 테스트 | `#BFD4F2` | 테스트만 추가 · 수정 |
| 설정 | `#EDEDED` | 빌드 · 의존성 · Docker · CI |
| 프론트 연동 | `#FBCA04` | 응답 모양 · 쿠키 등 `lftall-web` 과 맞춰야 하는 것 |
| 급함 | `#B60205` | 다른 작업보다 먼저 |
| 보류 | `#FFFFFF` | 지금은 안 함 (나중에 다시) |
| 중복 | `#CFD3D7` | 같은 이슈가 이미 있음 |
