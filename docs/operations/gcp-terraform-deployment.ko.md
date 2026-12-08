# GCP Terraform 배포 가이드

## 1. 현재 배포 모델

My Pasture 백엔드는 같은 불변 Docker 이미지를 네 가지 실행 단위에서 사용하고, Admin은 별도 Next.js 이미지를 사용합니다.

| 실행 단위 | 역할 | 확장 정책 |
|---|---|---|
| Cloud Run API | REST, AI streaming, QT SSE | 요청량에 따라 자동 확장 |
| Cloud Run worker | 알림, 이메일 outbox, 오늘의 말씀, 정리 작업 | 최소/최대 1개 |
| Cloud Run migration Job | Flyway, JPA schema 검증, 1910 성경 멱등 적재 후 종료 | 배포마다 먼저 1회 실행 |
| Cloud Run embedding-backfill Job | 전체 성경 절의 pgvector embedding 생성 | 최초 적재 또는 모델 변경 시 명시적으로 실행 |
| Cloud Run Admin | Next.js 관리자 화면과 BFF | direct IAP, 최소 0개, 최대 1~2개 |

운영 데이터는 Cloud SQL PostgreSQL 17과 pgvector에 저장합니다. Redis 캐시, rate limit, Pub/Sub은 외부 IP가 없는 Compute Engine VM의 TLS Docker Redis를 사용합니다. 운영 API는 외부 HTTPS Load Balancer와 Cloud Armor를 통과하고 Cloud Run 기본 URL 직접 접근은 차단합니다.
Admin은 DB와 Redis에 직접 접근하지 않고 HTTPS API만 호출하며, Cloud Run direct IAP와 백엔드 `ADMIN` 역할로 이중 보호합니다.

## 2. 배포 전 준비

환경마다 GCP project를 분리합니다.

- `mypasture-staging`: 기능 및 실제 외부 연동 검증
- `mypasture-prod`: 운영 데이터와 사용자 트래픽
- 선택 사항 `mypasture-infra`: Terraform state와 배포 identity 관리

로컬 최초 bootstrap에는 Google Cloud CLI, Terraform 1.15 이상, Docker가 필요합니다.

```bash
gcloud auth login
gcloud auth application-default login
```

Owner 계정을 일상적인 배포에 사용하지 않습니다. 최초 IAM 구성 후 Terraform 관리자와 애플리케이션 배포자 역할을 분리합니다.

## 3. Remote state 생성

GCS bucket 이름은 전 세계에서 유일해야 합니다.

```bash
cd infra/terraform/bootstrap/state
cp terraform.tfvars.example terraform.tfvars
terraform init
terraform plan
terraform apply
```

생성되는 bucket은 public access prevention, uniform access, object versioning이 적용됩니다. bootstrap의 작은 local state도 민감한 운영 자료로 취급하고 안전한 저장소로 옮긴 뒤 로컬에서 제거합니다.

환경별 backend를 초기화합니다.

```bash
cd infra/terraform/environments/staging
terraform init \
  -backend-config="bucket=YOUR_STATE_BUCKET" \
  -backend-config="prefix=mypasture/staging/platform"
```

운영은 prefix를 `mypasture/prod/platform`으로 바꿉니다. staging과 prod가 같은 state나 Terraform CLI workspace를 공유하지 않게 합니다.

## 4. 기반 리소스 우선 생성

`terraform.tfvars.example`을 `terraform.tfvars`로 복사하고 실제 프로젝트 식별자와 공개 설정만 채웁니다. 비밀번호, OpenAI key, Firebase JSON은 넣지 않습니다.

`monthly_budget_amount`와 `budget_currency_code`는 결제 계정의 통화와 일치해야 합니다. 한국 원화 결제 계정 예시는 `150000`, `KRW`이며 50%, 80%, 100% 도달 시 결제 계정 기본 수신자에게 알림을 보냅니다. 예산은 지출을 자동 차단하지 않으므로 별도의 할당량과 서비스 한도도 함께 운영합니다.

첫 apply에서는 다음 값을 유지합니다.

```hcl
deploy_runtime = false
```

```bash
terraform fmt -check -recursive ../..
terraform validate
terraform plan -out=bootstrap.tfplan
terraform apply bootstrap.tfplan
```

이 단계는 VPC, Cloud SQL, Redis VM, backend/admin Artifact Registry, secret container, runtime service account를 생성하지만 아직 Cloud Run을 만들지 않습니다.

## 5. DB 계정과 extension 준비

DB 계정 비밀번호는 Terraform이 관리하지 않습니다. Cloud SQL Auth Proxy와 `psql`로 관리자 연결을 만든 뒤 interactive `\password`를 사용합니다. 명령 인자나 shell history에 비밀번호를 남기지 않습니다.

```sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE ROLE mypasture_migrator LOGIN;
CREATE ROLE mypasture_app LOGIN;
\password mypasture_migrator
\password mypasture_app

ALTER DATABASE mypasture OWNER TO mypasture_migrator;
\connect mypasture
ALTER SCHEMA public OWNER TO mypasture_migrator;

GRANT CONNECT ON DATABASE mypasture TO mypasture_app;
GRANT USAGE ON SCHEMA public TO mypasture_app;
ALTER DEFAULT PRIVILEGES FOR ROLE mypasture_migrator IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO mypasture_app;
ALTER DEFAULT PRIVILEGES FOR ROLE mypasture_migrator IN SCHEMA public
  GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO mypasture_app;
ALTER DEFAULT PRIVILEGES FOR ROLE mypasture_migrator IN SCHEMA public
  GRANT EXECUTE ON FUNCTIONS TO mypasture_app;
```

extension은 관리자 계정으로 미리 생성합니다. migration 계정에 `cloudsqlsuperuser`를 상시 부여하지 않기 위한 조치입니다.

## 6. Secret payload 등록

Terraform output의 `secret_ids` 목록을 기준으로 값을 등록합니다. 다음 방식은 값을 터미널 인자에 남기지 않고 표준 입력으로 받습니다.

```bash
gcloud secrets versions add SECRET_ID --data-file=-
```

입력 후 `Ctrl+D`로 종료합니다. 필수 secret은 application/migration DB password, Redis password, JWT secret, OpenAI API key, AI privacy hash secret, 쿠폰 코드 pepper, SMTP 계정, email verification HMAC secret입니다. FCM을 켠 경우 Firebase service account JSON도 필요합니다.

실제 SMTP가 준비되지 않은 staging은 이메일 인증과 비밀번호 재설정을 `log`, 오늘의 말씀 장애 메일을 `disabled`로 배포합니다. 이 경우 SMTP username/password version은 필요하지 않으며, production은 기본값인 `smtp`와 검증된 발신자 및 실제 Secret version을 사용해야 합니다. 로그 전달은 인증 코드를 애플리케이션 로그에 남기므로 staging 접근 권한도 운영자에게만 제한합니다.

Redis VM에는 별도 CA, 서버 인증서, 서버 개인키가 필요합니다. 서버 인증서 SAN에는 Terraform의 `redis_internal_ip`와 VM 이름을 포함합니다. 비밀번호와 개인키는 명령 인자, Terraform 변수, Terraform state에 넣지 않고 Secret Manager version으로 등록합니다.

전환 시에는 먼저 다음처럼 두 Redis를 병행 운영합니다.

```hcl
redis_backend      = "vm"
provision_redis_vm = true
retain_memorystore = true
```

IAP를 통한 VM 내부 검증에서 Docker 컨테이너 실행, TLS 인증서 검증, AUTH `PING`이 성공하고 애플리케이션 E2E를 통과한 후에만 별도 승인으로 `retain_memorystore = false`를 적용합니다.

VM 방식은 관리형 서비스보다 저렴할 수 있지만 OS/Redis 보안 업데이트, 디스크 스냅샷, 인증서 교체, 장애 복구가 운영자 책임입니다. 현재 구성은 단일 노드이고 AOF가 VM 부팅 디스크에 있으므로 VM 재부팅에는 유지되지만 VM 재생성에는 보존되지 않습니다. Redis를 영속 데이터의 원본으로 사용하지 말고, 운영 전 별도 데이터 디스크 또는 스냅샷 복구 절차를 검증합니다.

Firebase JSON은 파일로 등록한 후 원본 파일의 로컬 보관 정책을 확인합니다.

```bash
gcloud secrets versions add SECRET_ID --data-file=/secure/path/firebase-service-account.json
```

## 7. 최초 이미지와 runtime 생성

Artifact Registry 이름은 Terraform output에서 확인합니다. 이미지는 `latest` 대신 commit SHA로 고정합니다.

```bash
gcloud auth configure-docker asia-northeast3-docker.pkg.dev
IMAGE="ARTIFACT_REPOSITORY/api:GIT_COMMIT_SHA"
docker build --tag "${IMAGE}" .
docker push "${IMAGE}"
```

`container_image`을 이 값으로 바꾸고 첫 단계에서는 migration Job만 생성합니다. API와 worker는 아직 생성하지 않습니다.

```hcl
deploy_runtime  = true
deploy_services = false
```

```bash
terraform plan -out=runtime.tfplan
terraform apply runtime.tfplan
```

운영 환경은 output의 `load_balancer_ip`를 `api.mypasture.app` A record로 연결합니다. DNS 전파 후 Google managed certificate가 `ACTIVE`가 되었는지 확인해야 합니다.

### API 사용자 도메인 연결

staging에서 외부 Load Balancer를 검증할 때도 환경 입력으로 기능을 명시적으로 켭니다.

```hcl
enable_external_load_balancer = true
api_domain                    = "api.mypasture.app"
```

적용 후 Terraform output에서 고정 IP를 확인합니다.

```bash
terraform output -json | jq -r '.deployment.value.load_balancer_ip'
```

Cloudflare DNS에는 다음 A record를 생성합니다.

| Type | Name | IPv4 address | Proxy status | TTL |
|---|---|---|---|---|
| `A` | `api` | Terraform output의 `load_balancer_ip` | `DNS only` | `Auto` |

Google 관리형 인증서는 공개 DNS가 Load Balancer 고정 IP를 직접 반환해야 검증할 수 있으므로 인증서가
`ACTIVE`가 될 때까지 Cloudflare Proxy를 켜지 않습니다. API는 GCP Load Balancer와 Cloud Armor를
보안 경계로 사용하므로 활성화 후에도 기본 정책은 `DNS only`입니다.

```bash
gcloud compute ssl-certificates describe mypasture-staging-api \
  --project=my-pasture --global \
  --format='yaml(managed.status,managed.domainStatus,expireTime)'

curl --fail --silent --show-error \
  https://api.mypasture.app/actuator/health/readiness | jq -e '.status == "UP"'
```

Serverless NEG를 사용하는 global Backend Service에는 `timeout_sec`를 지정하지 않습니다. 요청 제한은
Cloud Run 서비스의 timeout과 애플리케이션의 streaming/timeout 정책에서 관리합니다.

## 8. 최초 migration, 성경 적재와 검증

```bash
gcloud run jobs execute mypasture-staging-migration \
  --region=asia-northeast3 --wait
```

마이그레이션 Job은 schema 변경 후 이미지에 포함된 1910 성경을 동기화합니다. 완료 로그에서 `books=66`,
`chapters=1189`, `verses=30991`, `empty=1`을 확인합니다. 마이그레이션 성공 후에만 API와 worker를 생성합니다.
API와 worker에서는 Flyway와 성경 import가 비활성화됩니다.

```hcl
deploy_runtime  = true
deploy_services = true
```

```bash
terraform plan -out=services.tfplan
terraform apply services.tfplan

gcloud run services describe mypasture-staging-worker --region=asia-northeast3
gcloud run services describe mypasture-staging-api --region=asia-northeast3
curl --fail https://STAGING_API/actuator/health/readiness
```

OpenAI embedding 비용을 승인한 뒤 전용 Job을 한 번 실행합니다. migration Job과 달리 이 단계는 일반 배포마다
자동 실행하지 않습니다.

```bash
gcloud run jobs execute mypasture-staging-embedding-backfill \
  --region=asia-northeast3 --wait
```

관리자 API `GET /api/v1/admin/ai/embeddings`에서 `indexedVerses == totalVerses`와
`remainingVerses == 0`을 확인한 다음 자유 질문 RAG를 검증합니다. Job은 동일 모델·차원·본문 hash가 이미
저장된 절을 건너뛰며, 로그에 embedding token과 예상 비용 합계를 남깁니다.

로그인, JWT 갱신, 이메일, FCM 실제 기기, AI RAG streaming, QT 참여와 SSE를 순서대로 검증합니다.

## 9. GitHub Actions 배포

Google service account JSON key는 저장하지 않습니다. `bootstrap/github-actions` Terraform root가 GitHub
OIDC를 신뢰하는 Workload Identity Federation provider와 환경별 배포 service account를 생성합니다.
repository 이름과 함께 GitHub의 변경 불가능한 repository ID, owner ID, `refs/heads/main`을 검증하므로
repository 이름이 다른 계정에서 재사용되어도 배포 권한을 얻을 수 없습니다.

Admin 저장소는 별도 WIF provider와 deploy service account를 사용합니다. 최초 이미지와 IAP 적용 순서는
[`admin-cloud-run-operations.ko.md`](admin-cloud-run-operations.ko.md)를 따릅니다.

배포 service account의 기본 권한은 다음 범위로 제한합니다.

- `roles/artifactregistry.writer`
- `roles/run.developer`
- runtime service account에 대한 `roles/iam.serviceAccountUser`

플랫폼 Terraform에서 Artifact Registry와 runtime service account를 먼저 만든 뒤 OIDC bootstrap을 적용합니다.

```bash
cd infra/terraform/bootstrap/github-actions
cp terraform.tfvars.example terraform.tfvars

gh api repos/ByeongDoo-Han/mypasture-backend --jq '.id'
gh api users/ByeongDoo-Han --jq '.id'

terraform init \
  -backend-config="bucket=YOUR_STATE_BUCKET" \
  -backend-config="prefix=mypasture/bootstrap/github-actions"
terraform plan -out=github-actions.tfplan
terraform apply github-actions.tfplan
terraform output github_environment_variables
```

GitHub의 `staging`, `prod` Environment에 다음 variables를 등록합니다.

| 변수 | 의미 |
|---|---|
| `GCP_PROJECT_ID` | 환경별 project ID |
| `GCP_REGION` | `asia-northeast3` |
| `GCP_ARTIFACT_REPOSITORY` | Terraform이 만든 repository ID |
| `GCP_WORKLOAD_IDENTITY_PROVIDER` | WIF provider 전체 resource name |
| `GCP_DEPLOY_SERVICE_ACCOUNT` | 배포 service account email |
| `API_HEALTH_URL` | 배포 후 검사할 HTTPS API 주소 |

`main` push의 `Server CI`는 모든 검사가 통과하고 변경 선택 결과의 `runtime`이 참이면 같은 실행 안에서
`Deploy Server to GCP` workflow를 호출해 staging에 자동 배포합니다. 같은 실행에서 호출하므로 OIDC token의 ref가
`refs/heads/main`이 되고, CI가 검증한 commit SHA를 그대로 배포합니다. `workflow_run`은 기본 branch(`dev`)에서 실행되어
WIF 조건을 통과하지 못하므로 사용하지 않습니다. `main`의 CI 실행은 배포 도중 취소되지 않도록 다음 push가 와도 이어서 실행합니다.
production은 `main`에서 수동 실행하며 `prod` GitHub Environment에는 required reviewer를 설정합니다.

워크플로는 Linux amd64 이미지를 commit SHA로 build하고 digest로 고정한 뒤 다음 순서를 지킵니다.

1. 현재 API, worker, migration, embedding Job 이미지를 기록합니다.
2. migration Job 이미지를 갱신하고 성공할 때까지 기다립니다.
3. 유료 embedding backfill은 실행하지 않고 Job 이미지만 갱신합니다.
4. worker와 API를 순서대로 배포합니다.
5. readiness, 성경 번역본, 66권 목록을 smoke test합니다.
6. 배포 단계가 실패하면 기록한 이미지로 API, worker와 두 Job을 복구합니다.

DB migration은 자동 롤백되지 않습니다. Flyway 변경은 반드시 이전·신규 애플리케이션이 함께 사용할 수 있는
expand/contract 방식으로 작성해야 합니다. migration 자체가 실패하면 API와 worker는 갱신되지 않습니다.

## 10. 롤백과 DB 변경 정책

- 애플리케이션 장애: 직전 정상 Cloud Run revision으로 traffic을 복원합니다.
- migration 실패: worker와 API를 갱신하지 않고 배포를 중단합니다.
- DB migration: 구버전과 신버전이 함께 동작하는 확장 변경을 먼저 배포하고 제거는 다음 release에서 수행합니다.
- 파괴적 SQL과 데이터 대량 변환은 일반 Flyway release와 분리합니다.
- 운영 apply 전 Cloud SQL backup과 PITR 상태를 확인하고 정기적으로 복구 훈련을 수행합니다.

## 11. 운영 승인 체크리스트

- [ ] staging Terraform plan/apply 및 E2E 통과
- [ ] Artifact Registry 취약점 검사 결과 검토
- [ ] secret version과 runtime IAM 최소 권한 확인
- [ ] Admin direct IAP 활성화, 운영자 member와 비ADMIN 접근 거부 확인
- [ ] Admin runtime service account에 DB·Redis·Secret 권한이 없는지 확인
- [ ] Cloud SQL HA, backup, PITR, deletion protection 확인
- [ ] Redis VM 외부 IP 없음, TLS/AUTH, private network와 IAP 접근만 허용 확인
- [ ] Redis AOF, 디스크 스냅샷, 인증서 교체와 VM 재생성 복구 훈련 확인
- [ ] 관리형 인증서 `ACTIVE`, `run.app` 직접 접근 차단 확인
- [ ] Cloud Armor와 애플리케이션 rate limit 동시 검증
- [ ] 5xx 알림, 예산 알림, 로그 민감정보 마스킹 확인
- [ ] 실제 기기 FCM/APNs와 SMTP 전달 확인
- [ ] 성경 66권, 1,189장, 30,991절 적재 및 빈 베드로전서 5장 정책 확인
- [ ] embedding Job 완료, 전체 index 수와 token 및 예상 비용 확인
- [ ] AI 비용 제한, timeout, streaming 재연결 확인
- [ ] 부하 테스트에서 DB connection과 Cloud Run max instance 한도 확인
- [ ] rollback 및 DB restore 훈련 완료

## 수동 추가 설정과 drift 관리

- 모듈이 직접 만들지 않는 API 설정(Kakao 웹 로그인, 광고 단위 ID, 이메일 인증 플래그 등)은 `api_extra_environment`,
  이미 존재하는 Secret을 API에 연결할 때는 `api_extra_secret_environment`(env 이름 → Secret ID)로 `terraform.tfvars`에 둡니다.
  Cloud Run 설정을 gcloud로 직접 바꾸면 다음 apply에서 되돌아가므로 같은 값을 tfvars에도 반영합니다.
- 실제 tfvars는 Git에 올리지 않습니다. apply 전에는 `terraform plan -detailed-exitcode`로 예상 밖 변경이 없는지 먼저 확인합니다.

## worker를 Redis VM에서 실행 (`worker_on_vm`)

`worker_on_vm = true`이면 Cloud Run worker 대신 Redis VM(`e2-small` 권장)에서 worker 컨테이너를 실행합니다.

- cloud-init이 `mypasture-worker-watch` systemd 서비스를 만들고, metadata `worker-image`·`worker-env`·`worker-secrets`가 바뀌면 Secret Manager 값을 받아 컨테이너를 다시 띄웁니다. 비밀값은 VM의 `/run`(tmpfs)에만 root 권한으로 둡니다.
- readiness가 통과하면 guest attribute `mypasture/worker`에 `UP <image>`를 기록합니다. 실패하면 `FAILED <image>`입니다.
- `worker-image`는 배포 워크플로가 관리하므로 Terraform은 최초 생성 뒤 값을 바꾸지 않습니다. 처음 켤 때는 apply 전에 현재 이미지를 넣습니다.
  `gcloud compute instances add-metadata <vm> --zone <zone> --metadata worker-image=<image>`
- VM에는 외부 IP가 없어 OpenAI·SMTP·Apple처럼 Google 밖의 서비스에 접속하려면 Cloud NAT가 필요합니다. Google API는 비공개 Google 액세스를 사용하므로 NAT가 필요 없습니다.
- staging은 `worker_nat_enabled = false`로 NAT를 만들지 않습니다. 2026-12-03부터 12-08까지 NAT 연결이 0건이었고 월 약 6,500원이 들었습니다.
  worker에서 AI 해설·임베딩·말씀 초안 생성, 장애 메일 또는 Apple 결제 검증을 켜기 전에 `environments/staging/main.tf`의 값을 `true`로 바꿔 먼저 적용합니다.
- Firebase 인증 파일 마운트는 아직 지원하지 않습니다.
- 배포 계정은 이 VM의 metadata 갱신과 guest attribute 조회만 할 수 있는 custom role을 받습니다.
- GitHub Environment 변수 `GCP_WORKER_VM`(VM 이름), `GCP_WORKER_VM_ZONE`을 설정하면 배포 워크플로가 VM으로 worker를 배포하고, 비어 있으면 Cloud Run worker를 갱신합니다.
- 상태 확인: `gcloud compute instances get-guest-attributes <vm> --zone <zone> --query-path=mypasture/worker`, 로그는 Cloud Logging의 `gcplogs` 컨테이너 로그입니다.
