# Cloudflare API edge (`api.mypasture.app`)

GCP 외부 HTTPS LB와 Cloud Armor 대신 Cloudflare Worker(`infra/cloudflare/api-edge`)가 `api.mypasture.app`을 받아 Cloud Run API의 run.app 주소로 전달합니다. 관리자 서비스는 Cloud Run 직접 IAP를 쓰므로 이 경로와 무관합니다.

## 구성

- Worker는 비밀 헤더 `X-Mypasture-Edge`를 붙입니다. API의 `EdgeOriginFilter`는 `EDGE_ORIGIN_ENFORCED=true`일 때 이 헤더가 없거나 틀린 요청을 403(`EDGE_REQUIRED`)으로 거부합니다. `/actuator/health/**`는 Cloud Run 상태 검사를 위해 예외입니다.
- 비밀값은 Secret Manager `mypasture-staging-edge-origin-secret`에 있고 Terraform state에는 넣지 않습니다. Worker에는 `wrangler secret put ORIGIN_SECRET`으로 같은 값을 넣습니다.
- Worker는 `X-Forwarded-For`를 `CF-Connecting-IP`로 덮어쓰고 `X-Forwarded-Host`, `X-Forwarded-Proto`를 설정합니다. 우회 요청은 필터가 막으므로 API의 요청 제한이 맨 앞 `X-Forwarded-For`를 신뢰할 수 있습니다.
- Workers rate limiting으로 IP당 분당 600회를 넘으면 429를 돌려줍니다(기존 Cloud Armor와 같은 값, Cloudflare 위치별 집계).
- HTTP 요청은 HTTPS로 301 리다이렉트합니다.

## Terraform 플래그 (staging)

| 변수 | 효과 |
|---|---|
| `edge_proxy_enabled` | API ingress를 ALL로 열고 `EDGE_ORIGIN_SECRET`을 주입 |
| `edge_origin_enforced` | 비밀 헤더 강제 |
| `enable_external_load_balancer` | `false`면 LB·Cloud Armor·인증서·고정 IP 삭제 |

## 전환 절차

1. 비밀값 생성: `openssl rand -base64 48 | tr -d '\n' | gcloud secrets versions add mypasture-staging-edge-origin-secret --data-file=-`(Secret은 1단계 apply가 만듭니다. apply 전에 `gcloud secrets create`로 먼저 만들고 import해도 됩니다.)
2. `edge_proxy_enabled = true`로 apply → API 새 리비전, ingress ALL
3. Worker 배포: `cd infra/cloudflare/api-edge && gcloud secrets versions access latest --secret=mypasture-staging-edge-origin-secret | npx wrangler secret put ORIGIN_SECRET && npx wrangler deploy`
   - custom domain이 기존 `api` DNS 레코드와 겹치면 Cloudflare 대시보드에서 기존 A 레코드를 지우고 다시 배포합니다.
4. `https://api.mypasture.app/actuator/health/readiness`와 앱 주요 화면 확인
5. `edge_origin_enforced = true`로 apply → run.app 주소 직접 호출이 403인지 확인
6. `enable_external_load_balancer = false`로 apply → LB 제거

## 되돌리기

LB를 지우기 전(6단계 전)에는 Worker custom domain을 제거하고 `api` A 레코드를 LB 고정 IP로 되돌린 뒤 `edge_origin_enforced = false`로 apply합니다. LB를 지운 뒤에는 Worker를 고치는 쪽으로 대응합니다.
