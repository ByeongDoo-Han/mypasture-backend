# 작업 계약 MP-259 성경 장 완독

## Requirement

예배 중 일부 절을 읽거나 마지막 절로 이동하는 경우에도 읽기 위치를 저장할 수 있어야 합니다. 사용자가 장 전체 읽음을 직접 확정하면 오늘의 완독을 저장하고 앱 본문에서 확인할 수 있게 합니다.

## Existing System

서버 `4da24c72`에는 읽기 상태와 날짜별 이력이 이미 있으며 앱 `500d298d`에는 명시적 완독 버튼이 있습니다. 현재 서버는 마지막 절 위치만으로 완독을 추정합니다. 예배 기록은 절 범위와 들은 내용을 독립적으로 저장합니다.

[서버 #259](https://github.com/ByeongDoo-Han/mypasture-backend/issues/259) · [앱 #254](https://github.com/ByeongDoo-Han/mypasture-app/issues/254)

## Impact

Medium 규모의 읽기 기능 개선입니다. 서버의 저장 의미가 날짜별 활동과 완독 업적에 영향을 주므로 서버 전체 검사와 PostgreSQL 검증을 수행합니다. 앱에는 인증된 읽기 이력 캐시와 저장 상태만 추가하므로 기능·계정 경계에 한정해 검사합니다. 예배 기록과 운영 배포는 별도 범위입니다.

## Work Breakdown

| 역할 | 담당 | 허용 경로 |
| --- | --- | --- |
| Lead·구현 | /root | 서버 읽기 서비스, OpenAPI, HTTP 예제, 읽기 통합 검사와 이 문서. 앱 성경 본문·읽기 API·완독 상태, 관련 PWA 검증과 작업 기록 |
| 독립 QA·Review | /root/completion_review | 두 작업 트리의 diff와 증거를 읽기 전용으로 검토하고 수정 요청 전달 |

## Contracts

- API v1 확정. 기존 인증 `PUT /api/v1/reading/progress`는 실제 절과 시간대를 검증하고 `completed=true`가 있는 요청을 완독으로 저장합니다. `false` 또는 생략은 읽기 위치 저장이며 과거 완독 상태는 단조 증가합니다. 인증과 400 오류 계약은 기존과 같습니다. 기존 앱도 장 완독 버튼에서 `true`를 전송합니다.
- 기존 `GET /api/v1/reading/history?from=YYYY-MM-DD&to=YYYY-MM-DD`에서 한국 날짜의 본인 이력을 조회합니다. 앱은 권·장 단위로 오늘 완료 여부를 표시합니다. 같은 날짜의 다른 번역본도 같은 장으로 판단합니다.
- DB. 기존 사용자 행 잠금과 상태·날짜 unique 제약을 사용합니다. migration이나 기존 기록 보정은 없습니다.
- Event. 신규 이벤트는 없습니다. 최초 장 또는 날짜별 완독의 기존 업적 갱신을 사용합니다.
- 앱 내부 계약. 서버 성공으로 확인된 오늘 기록만 완료로 표시하며 계정·세션·일자가 다른 결과를 구분합니다.
- 환경 변수. 변경 없음.

## Dependencies

서버와 앱은 기존 요청·응답 형식을 재사용합니다. 명시적 완료 판정이 적용된 사용 환경을 제공하려면 서버가 선행합니다.

## Risks

마지막 절 저장을 완독의 근거로 사용하던 호출자가 있는지 확인합니다. 같은 날 반복·동시 요청, 이미 완료한 장의 읽기 위치 갱신, 날짜 전환과 계정 전환을 검증합니다.

## Definition of Done

- [x] 마지막 절 위치 저장과 명시적 완독을 구분
- [x] 저장 중·성공·실패 상태, 재진입, 번역본·세션·날짜 분리 확인
- [x] 관련 서버·앱 검증과 독립 QA·Review 결과 기록

## 검증 계획

읽기 API 통합·활동·업적, 전체 Gradle 검사와 실제 PostgreSQL 조회를 확인합니다. 앱은 타입·웹 빌드, 완독 및 계정 격리 PWA 회귀와 휴대폰·데스크톱 상태를 확인합니다.

## 구현 인수인계와 검증 결과

서버 `4da24c72`에서 읽기 서비스, OpenAPI·HTTP 예제, 읽기·업적 테스트와 활동 문서를 변경했습니다. 앱 `500d298d`에서 본문 완료 상태, 날짜별 읽기 이력 API 연동, 계정 격리 PWA 테스트와 활동 문서를 변경했습니다.

| 검사 | 환경 | 결과 |
| --- | --- | --- |
| `./gradlew test --tests '*ReadingActivityIntegrationTests' --tests '*ActivityCalendarControllerTests' --tests '*AchievementControllerTests' --no-daemon` | JDK 17, H2 | 25개 통과, 실패·건너뜀 0개, 1분 40초 |
| `./gradlew test --no-daemon` | JDK 17, 기본 테스트 설정 | 431개 발견, 395개 통과, 36개 건너뜀, 실패 0개, 14분 1초 |
| `./gradlew test --tests '*ReadingActivityIntegrationTests' --tests '*ActivityCalendarControllerTests' --no-daemon` | JDK 17, PostgreSQL 16.15 | 10개 통과, 실패·건너뜀 0개, 38초. 빈 DB에서 Flyway 57개 적용, 최종 v42.15 |
| 양쪽 저장소 `git diff --check` | 작업 트리 | 통과 |

앱은 단위 검사 72개와 PWA 검사 74개가 통과했고 타입 검사, 웹 빌드·호스팅 검사, iOS·Android JavaScript 번들 생성이 완료되었습니다. 앱 검사별 명령과 실기기 확인 범위는 앱 작업 기록에 있습니다.

로컬 근거 디렉터리는 `/private/tmp/mypasture-chapter-completion.GNJ0xT`입니다. `server-tested-files.sha256`에 대상 파일을, `server-focused-final.log`, `server-full.log`, `server-postgres.log` 및 `h2-focused/`, `h2-full/`, `pg-focused/`에 결과를 보관합니다.

## 독립 QA·Review

`/root/completion_review`가 위 기준 커밋의 실제 diff, 계약, 파일 해시 및 검사 보고서를 독립 확인했습니다. 이력 조회 중 중복 입력 방지와 버튼 접근성 이름 명시를 반영했습니다. 재검토에서 미해결 BLOCKER·HIGH는 없었습니다. 실기기와 화면 낭독기는 미검증입니다. 최종 커밋 CI·PR·운영 배포는 미실행입니다.
