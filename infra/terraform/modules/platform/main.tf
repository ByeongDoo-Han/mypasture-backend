locals {
  resource_prefix     = "mypasture-${var.environment}"
  memorystore_enabled = var.redis_backend == "memorystore" || var.retain_memorystore
  smtp_enabled = contains([
    var.email_verification_delivery,
    var.password_reset_delivery,
    var.daily_word_incident_email_delivery,
  ], "smtp")

  required_services = setunion(
    toset([
      "artifactregistry.googleapis.com",
      "billingbudgets.googleapis.com",
      "cloudbuild.googleapis.com",
      "cloudresourcemanager.googleapis.com",
      "compute.googleapis.com",
      "iam.googleapis.com",
      "iap.googleapis.com",
      "monitoring.googleapis.com",
      "run.googleapis.com",
      "secretmanager.googleapis.com",
      "serviceusage.googleapis.com",
      "servicenetworking.googleapis.com",
      "sqladmin.googleapis.com",
    ]),
    local.memorystore_enabled ? toset(["redis.googleapis.com"]) : toset([]),
  )
}

data "google_project" "current" {
  project_id = var.project_id
}

resource "google_project_service" "required" {
  for_each = local.required_services

  project            = var.project_id
  service            = each.value
  disable_on_destroy = false
}

resource "google_artifact_registry_repository" "backend" {
  project       = var.project_id
  location      = var.region
  repository_id = "${local.resource_prefix}-backend"
  description   = "Immutable My Pasture backend images"
  format        = "DOCKER"

  cleanup_policies {
    id     = "delete-untagged"
    action = "DELETE"
    condition {
      tag_state  = "UNTAGGED"
      older_than = "2592000s"
    }
  }

  # Every deploy pushes a SHA tag; keep the latest 10 for rollback and delete older images after 30 days.
  cleanup_policies {
    id     = "delete-old-images"
    action = "DELETE"
    condition {
      tag_state  = "ANY"
      older_than = "2592000s"
    }
  }

  cleanup_policies {
    id     = "keep-recent-images"
    action = "KEEP"
    most_recent_versions {
      keep_count = 10
    }
  }

  depends_on = [google_project_service.required]
}

resource "google_artifact_registry_repository" "admin" {
  project       = var.project_id
  location      = var.region
  repository_id = "${local.resource_prefix}-admin"
  description   = "Immutable My Pasture admin images"
  format        = "DOCKER"

  cleanup_policies {
    id     = "delete-untagged"
    action = "DELETE"
    condition {
      tag_state  = "UNTAGGED"
      older_than = "2592000s"
    }
  }

  # Every deploy pushes a SHA tag; keep the latest 10 for rollback and delete older images after 30 days.
  cleanup_policies {
    id     = "delete-old-images"
    action = "DELETE"
    condition {
      tag_state  = "ANY"
      older_than = "2592000s"
    }
  }

  cleanup_policies {
    id     = "keep-recent-images"
    action = "KEEP"
    most_recent_versions {
      keep_count = 10
    }
  }

  depends_on = [google_project_service.required]
}

resource "google_service_account" "runtime" {
  project      = var.project_id
  account_id   = "${local.resource_prefix}-runtime"
  display_name = "My Pasture ${var.environment} runtime"

  depends_on = [google_project_service.required]
}

resource "google_service_account" "admin" {
  project      = var.project_id
  account_id   = "${local.resource_prefix}-admin"
  display_name = "My Pasture ${var.environment} admin runtime"
  description  = "Runs the admin BFF without direct database or Redis permissions"

  depends_on = [google_project_service.required]
}

resource "google_project_iam_member" "runtime_roles" {
  for_each = toset([
    "roles/cloudsql.client",
    "roles/logging.logWriter",
    "roles/monitoring.metricWriter",
  ])

  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.runtime.email}"
}
