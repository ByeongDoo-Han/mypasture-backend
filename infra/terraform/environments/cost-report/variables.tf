variable "project_id" {
  description = "Project that holds the billing export dataset and runs the report."
  type        = string
}

variable "region" {
  description = "Cloud Run job and Cloud Scheduler region."
  type        = string
  default     = "asia-northeast3"
}

variable "billing_dataset_id" {
  description = "BigQuery dataset selected as the Cloud Billing standard usage cost export target."
  type        = string
  default     = "billing_export"
}

variable "billing_dataset_location" {
  description = "Multi-region datasets receive the previous month's data retroactively when export is enabled."
  type        = string
  default     = "US"
}

variable "schedule" {
  description = "Cron schedule in Asia/Seoul time."
  type        = string
  default     = "0 9 * * *"
}

variable "python_image" {
  description = "Stock Python image; the report uses only the standard library."
  type        = string
  default     = "mirror.gcr.io/library/python:3.13-alpine"
}
