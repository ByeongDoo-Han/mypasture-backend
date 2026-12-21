# Cloud Scheduler가 매분 worker의 tick을 호출합니다. worker는 내부 ingress이고 이 계정만 호출할 수 있습니다.
resource "google_service_account" "worker_scheduler" {
  count = length(google_cloud_run_v2_service.worker)

  project      = var.project_id
  account_id   = "${local.resource_prefix}-worker-tick"
  display_name = "My Pasture ${var.environment} worker scheduler"

  depends_on = [google_project_service.required]
}

resource "google_cloud_run_v2_service_iam_member" "worker_scheduler_invoker" {
  count = length(google_cloud_run_v2_service.worker)

  project  = var.project_id
  location = var.region
  name     = google_cloud_run_v2_service.worker[0].name
  role     = "roles/run.invoker"
  member   = google_service_account.worker_scheduler[0].member
}

resource "google_cloud_scheduler_job" "worker_tick" {
  count = length(google_cloud_run_v2_service.worker)

  project          = var.project_id
  region           = var.region
  name             = "${local.resource_prefix}-worker-tick"
  description      = "Runs due background jobs on the worker every minute"
  schedule         = "* * * * *"
  time_zone        = "Etc/UTC"
  attempt_deadline = "540s"

  # 다음 분의 tick이 곧 다시 호출하므로 재시도하지 않습니다.
  retry_config {
    retry_count = 0
  }

  http_target {
    http_method = "POST"
    uri         = "${google_cloud_run_v2_service.worker[0].uri}/internal/worker/tick"

    oidc_token {
      service_account_email = google_service_account.worker_scheduler[0].email
      audience              = google_cloud_run_v2_service.worker[0].uri
    }
  }

  depends_on = [google_cloud_run_v2_service_iam_member.worker_scheduler_invoker]
}
