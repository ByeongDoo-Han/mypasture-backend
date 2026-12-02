locals {
  name            = "mypasture-cost-report"
  webhook_secret  = "cost-report-slack-webhook"
  scheduler_scope = "https://www.googleapis.com/auth/cloud-platform"
}

resource "google_project_service" "apis" {
  for_each = toset([
    "bigquery.googleapis.com",
    "cloudscheduler.googleapis.com",
    "run.googleapis.com",
    "secretmanager.googleapis.com",
  ])

  service            = each.value
  disable_on_destroy = false
}

# Cloud Billing writes here once standard usage cost export is enabled in the Console.
resource "google_bigquery_dataset" "billing_export" {
  dataset_id    = var.billing_dataset_id
  location      = var.billing_dataset_location
  friendly_name = "Cloud Billing export"
  description   = "Cloud Billing standard usage cost export read by the daily Slack cost report."

  depends_on = [google_project_service.apis]

  lifecycle {
    prevent_destroy = true
  }
}

# Only the secret is managed here; the Slack webhook URL is added as a version outside Terraform.
resource "google_secret_manager_secret" "slack_webhook" {
  secret_id = local.webhook_secret

  replication {
    auto {}
  }

  depends_on = [google_project_service.apis]
}

resource "google_service_account" "job" {
  account_id   = "cost-report-job"
  display_name = "GCP cost report job"
  description  = "Reads the billing export and posts the daily cost report to Slack"
}

resource "google_service_account" "scheduler" {
  account_id   = "cost-report-scheduler"
  display_name = "GCP cost report scheduler"
  description  = "Starts the daily cost report Cloud Run job"
}

resource "google_project_iam_member" "job_query" {
  project = var.project_id
  role    = "roles/bigquery.jobUser"
  member  = google_service_account.job.member
}

resource "google_bigquery_dataset_iam_member" "job_read" {
  dataset_id = google_bigquery_dataset.billing_export.dataset_id
  role       = "roles/bigquery.dataViewer"
  member     = google_service_account.job.member
}

resource "google_secret_manager_secret_iam_member" "job_webhook" {
  secret_id = google_secret_manager_secret.slack_webhook.id
  role      = "roles/secretmanager.secretAccessor"
  member    = google_service_account.job.member
}

resource "google_cloud_run_v2_job" "report" {
  name                = local.name
  location            = var.region
  deletion_protection = false

  template {
    task_count = 1

    template {
      service_account = google_service_account.job.email
      max_retries     = 1
      timeout         = "300s"

      containers {
        image   = var.python_image
        command = ["python", "-c", file("${path.module}/report.py")]

        env {
          name  = "BILLING_PROJECT"
          value = var.project_id
        }
        env {
          name  = "BILLING_DATASET"
          value = google_bigquery_dataset.billing_export.dataset_id
        }
        env {
          name  = "BILLING_DATASET_LOCATION"
          value = google_bigquery_dataset.billing_export.location
        }
        env {
          name  = "SLACK_WEBHOOK_SECRET"
          value = google_secret_manager_secret.slack_webhook.secret_id
        }

        resources {
          limits = {
            cpu    = "1"
            memory = "512Mi"
          }
        }
      }
    }
  }

  depends_on = [
    google_project_service.apis,
    google_project_iam_member.job_query,
    google_bigquery_dataset_iam_member.job_read,
    google_secret_manager_secret_iam_member.job_webhook,
  ]
}

resource "google_cloud_run_v2_job_iam_member" "scheduler_run" {
  name     = google_cloud_run_v2_job.report.name
  location = var.region
  role     = "roles/run.invoker"
  member   = google_service_account.scheduler.member
}

resource "google_cloud_scheduler_job" "daily" {
  name             = local.name
  region           = var.region
  description      = "Posts yesterday's GCP cost summary to Slack"
  schedule         = var.schedule
  time_zone        = "Asia/Seoul"
  attempt_deadline = "320s"

  retry_config {
    retry_count = 1
  }

  http_target {
    http_method = "POST"
    uri         = "https://run.googleapis.com/v2/${google_cloud_run_v2_job.report.id}:run"

    oauth_token {
      service_account_email = google_service_account.scheduler.email
      scope                 = local.scheduler_scope
    }
  }

  depends_on = [google_cloud_run_v2_job_iam_member.scheduler_run]
}
