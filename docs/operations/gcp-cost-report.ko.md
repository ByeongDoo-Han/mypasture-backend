# GCP 일일 비용 Slack 리포트

매일 오전 9시(KST)에 전날(KST) GCP 비용을 목장성경 Slack 채널로 보냅니다.

- 총 비용(크레딧 차감 후)과 직전 7일 평균 대비 증감
- 이번 달 누적 비용
- 프로젝트별(둘 이상일 때)·서비스별 비용

## 구성

| 구성 요소 | 역할 |
| --- | --- |
| BigQuery `billing_export` (US) | Cloud Billing 표준 사용량 비용 내보내기 대상. multi-region이라 설정 시 이전 달부터 소급 적재됩니다. |
| Cloud Scheduler `mypasture-cost-report` | `0 9 * * *` Asia/Seoul에 Cloud Run Job 실행 |
| Cloud Run Job `mypasture-cost-report` | [`report.py`](../../infra/terraform/environments/cost-report/report.py)를 표준 Python 이미지로 실행 (이미지 빌드 없음) |
| Secret `cost-report-slack-webhook` | Slack Incoming Webhook URL. Terraform은 secret만 만들고 값은 넣지 않습니다. |

Terraform root는 [`infra/terraform/environments/cost-report`](../../infra/terraform/environments/cost-report)이며 staging 플랫폼 state와 분리합니다.

## 최초 설정

1. 리소스를 만듭니다.

   ```bash
   cd infra/terraform/environments/cost-report
   cp terraform.tfvars.example terraform.tfvars
   terraform init \
     -backend-config="bucket=my-pasture-terraform-state" \
     -backend-config="prefix=mypasture/ops/cost-report"
   terraform apply
   ```

2. Console의 **결제 → 결제 내보내기 → BigQuery 내보내기**에서 **표준 사용량 비용**을 프로젝트 `my-pasture`, dataset `billing_export`로 설정합니다. 이 설정은 API로 할 수 없습니다. 테이블 `gcp_billing_export_v1_<결제 계정 ID>`가 생기기까지 몇 시간 걸릴 수 있습니다.

3. 목장성경 Slack 워크스페이스에서 앱을 만들고 **Incoming Webhooks**를 켠 뒤 받을 채널의 webhook URL을 발급합니다. URL을 저장소나 채팅에 남기지 않고 secret version으로만 추가합니다.

   ```bash
   read -rs WEBHOOK && printf '%s' "$WEBHOOK" | gcloud secrets versions add cost-report-slack-webhook --data-file=- --project=my-pasture; unset WEBHOOK
   ```

4. 수동으로 한 번 실행해 메시지를 확인합니다. 특정 날짜는 `REPORT_DATE`로 지정합니다.

   ```bash
   gcloud run jobs execute mypasture-cost-report --region=asia-northeast3 --project=my-pasture --wait
   gcloud run jobs execute mypasture-cost-report --region=asia-northeast3 --project=my-pasture --wait \
     --update-env-vars=REPORT_DATE=2026-12-01
   ```

## 동작과 한계

- 비용은 `DATE(usage_start_time, 'Asia/Seoul')` 기준으로 묶고, `cost`에 `credits` 합계를 더한 순비용입니다.
- 내보내기는 하루에 여러 번 갱신되고 지연될 수 있어 전날 값이 이후 조금 바뀔 수 있습니다. 해당 날짜 데이터가 없으면 메시지에 그 사실을 표시합니다.
- 내보내기 테이블이 없으면 Slack에 설정 안내 경고를 보내고 Job은 실패로 끝납니다.
- 0.05 미만 서비스는 목록에서 생략합니다.
- webhook URL을 바꾸려면 새 secret version을 추가합니다. Job은 항상 `latest`를 읽습니다.
