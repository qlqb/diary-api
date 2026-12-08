# diary-api — 오늘조각 백엔드

오늘조각은 대학생이 시험과 과제까지 남은 공부를 계획하고 실행하도록 돕는 웹 앱입니다. 수업 시간표·아르바이트 일정·강의 자료·진도를 알려 주면 AI가 시험까지의 공부 계획 초안을 만들고, 사용자가 확인한 항목만 오늘 할 일과 주간 일정에 들어갑니다. 실제로 한 시간, 일부만 한 것, 미룬 것을 기록하면 다음 상담과 계획에 반영됩니다. 개인 프로젝트·자격증 준비도 같은 흐름으로 씁니다. 이 저장소는 그 서버(API)이고, 화면은 [diary-ui](https://github.com/qlqb/diary-ui)에 있습니다.

| 오늘: 지금 할 일과 남은 오늘 | 일정: AI 계획 초안(점선)을 확정 전에 미리 보기 |
|---|---|
| ![오늘 탭](docs/images/today.png) | ![일정 탭의 계획 초안](docs/images/plan-draft.png) |

스크린샷은 로컬 서버에서 가상 학생 데이터로 찍었습니다(2026-12-08). 오른쪽 그림의 점선 블록은 상담 패널에 시험 날짜·범위와 쓸 수 있는 시간을 말하고 계획을 요청한 뒤 AI가 만든 초안이고, 확정하기 전에는 일정에 저장되지 않습니다.

## 핵심 흐름

1. 자료를 올리고 AI와 상담한다. 시간표·진도·시험 범위는 말로 하거나 사진으로 보낸다.
2. AI가 기간 계획 초안을 만든다. 상담에서 말한 범위와 시간이 초안에 어떻게 담겼는지 서버가 판정해 함께 보여 준다.
3. 사용자가 확정한 항목만 실행 항목(`execution_items`)이 되어 오늘·일정에 놓인다.
4. 완료·일부 수행·이동·보류를 기록한다.
5. 기록과 상담에서 기억한 사실이 다음 상담과 계획의 입력이 된다.

AI가 만든 계획·일정 변경은 사용자가 확정하거나 적용하기 전까지 실제 데이터를 바꾸지 않습니다.

## 현재 상태

- **배포하지 않았습니다.** 개발자 PC의 로컬 환경에서만 돕니다. CORS는 `localhost`만 허용합니다.
- 화면의 여섯 탭(오늘·자료·프로젝트·계획·일정·기록)과 AI 상담 패널의 주 기능이 서버와 연결되어 동작합니다.
- AI 기능은 OpenAI API 키가 있어야 동작합니다. 키가 없으면 서버는 뜨고 AI 호출만 `503 AI_NOT_CONFIGURED`를 돌려줍니다.
- 일부만 된 것: 학습 이벤트는 1단계만 있습니다. 일기 API처럼 서버에만 있고 화면이 부르지 않는 엔드포인트가 약 40개 있습니다([docs/STATUS.md](docs/STATUS.md), 2026-11-26 조사).
- DB 마이그레이션 도구가 없습니다. `docs/sql/`의 증분 SQL을 날짜 순으로 손으로 적용합니다. 빈 DB에서 전체 스키마를 한 번에 만드는 파일은 아직 없습니다.

## 구조

```mermaid
flowchart LR
    UI["diary-ui<br/>React + Vite"] -- "REST · JWT<br/>상담 응답은 SSE" --> C

    subgraph API["diary-api (Spring Boot)"]
        C["Controller"] --> S["Service<br/>상태 전이·검증"]
        S --> M["MyBatis Mapper"]
        S --> AI["Spring AI 클라이언트"]
        S --> TF["Timefold<br/>주간 배치 미리보기"]
        W["백그라운드 작업자<br/>자료 분석·기억 정리 등"] --> S
    end

    M --> DB[("MySQL")]
    S --> FS[("업로드 파일<br/>로컬 디스크")]
    AI --> OAI["OpenAI API"]
    S -- "교재 목차 검색" --> WEB["서점 웹 페이지"]
```

## 기술 스택

- Java 21, Spring Boot 4.0.1, Spring Security + JWT(jjwt)
- MyBatis(Mapper XML), MySQL 8
- Spring AI 2.0(OpenAI), Timefold Solver 2.4
- 자료 본문 추출: PDFBox, Apache POI, hwplib·hwpxlib / 교재 목차 페이지 읽기: jsoup
- springdoc-openapi, Gradle, GitHub Actions

JPA를 쓰지 않습니다. SQL은 `src/main/resources/mapper/`의 XML에 있습니다.

## 실행 방법

필요한 것: JDK 21, MySQL 8.

`application.properties`는 DB 접속 정보와 JWT 시크릿을 환경변수로 읽습니다.

```powershell
$env:JWT_SECRET="your-jwt-secret"
$env:DB_URL="jdbc:mysql://localhost:3306/memo?serverTimezone=Asia/Seoul&characterEncoding=UTF-8"
$env:DB_USERNAME="your-db-username"
$env:DB_PASSWORD="your-db-password"

# AI 기능을 쓸 때만
$env:AI_PROVIDER="openai"
$env:OPENAI_API_KEY="your-openai-api-key"
$env:OPENAI_MODEL="gpt-5.6-luna"
```

```bash
./gradlew bootRun        # 기본 포트 8081
```

로그인 응답의 `token`을 `Authorization: Bearer {token}`으로 보냅니다. 서버를 띄운 뒤 `/v3/api-docs.yaml`에서 전체 엔드포인트를 볼 수 있습니다.

## 테스트 방법

통합 테스트는 사용자 DB(`memo`)가 아니라 스키마만 복제한 `memo_test`에 붙습니다.

```bash
bash scripts/test-db/prepare-memo-test.sh   # memo의 스키마로 memo_test를 다시 만든다(스키마가 바뀌면 다시 실행)
./gradlew test                              # 전체(DB 테스트 포함)
./gradlew test -PexcludeDbTests             # 실제 표가 필요한 DB 테스트를 뺀다(CI와 같다)
```

CI는 빈 MySQL에서 `-PexcludeDbTests`로 돕니다. 뺄 테스트 목록은 `build.gradle`의 `excludeDbTests` 블록이 기준입니다.

## 문서 지도

| 문서 | 내용 |
|---|---|
| [docs/PORTFOLIO.md](docs/PORTFOLIO.md) | 이 프로젝트에서 겪은 문제와 해결, AI를 쓴 방식, 규모 |
| [docs/product/README.md](docs/product/README.md) | 설계 문서 목록과 읽는 순서(설계의 기준) |
| [docs/product/12-product-thesis.md](docs/product/12-product-thesis.md) | 무엇을 만들고 무엇은 만들지 않는가 |
| [docs/product/99-changelog.md](docs/product/99-changelog.md) | 날짜별 확정 변경 이력 |
| [docs/api-spec.md](docs/api-spec.md) | API 계약의 뜻·오류 코드·날짜별 추가 필드 |
| [docs/context/](docs/context/) | 구조·규칙·도메인·스키마·API 요약 |
| [docs/handoff/](docs/handoff/README.md) | 기능별 작업·검증 기록 |
| [docs/STATUS.md](docs/STATUS.md) | 명세와 코드 대조 결과(2026-11-26) |

문서 수정 규칙은 [docs/product/README.md](docs/product/README.md)의 「문서 수정 기준」을 따릅니다.
