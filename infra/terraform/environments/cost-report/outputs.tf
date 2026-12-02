output "cost_report" {
  description = "Resources the operator finishes setting up by hand."
  value = {
    billing_dataset = "${var.project_id}.${google_bigquery_dataset.billing_export.dataset_id}"
    webhook_secret  = google_secret_manager_secret.slack_webhook.secret_id
    job             = google_cloud_run_v2_job.report.name
    scheduler       = google_cloud_scheduler_job.daily.name
  }
}
