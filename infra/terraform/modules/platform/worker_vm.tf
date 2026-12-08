# Runs the background worker as a container on the Redis VM instead of an always-on Cloud Run
# service. Deploys change only the `worker-image` metadata; the VM restarts the container and
# reports readiness through a guest attribute that the deploy workflow waits for.
locals {
  worker_vm_enabled = var.worker_on_vm && local.redis_vm_enabled && var.deploy_runtime
  worker_vm_secret_env = {
    for name, id in local.required_secret_env : name => google_secret_manager_secret.runtime[id].secret_id
  }
  worker_vm_environment = merge(local.worker_environment, {
    REDIS_CA_CERT_PATH = "file:/var/run/secrets/redis/server-ca.pem"
  })
  worker_vm_launcher  = <<-EOT
    #!/bin/bash
    # Starts the worker container from instance metadata. Secrets are fetched at start and kept
    # only in a root-only tmpfs file.
    set -euo pipefail
    MD=http://metadata.google.internal/computeMetadata/v1
    RUN=/run/mypasture-worker
    PROJECT_ID="${var.project_id}"
    REGISTRY="${var.region}-docker.pkg.dev"

    md() { curl --fail --silent --header "Metadata-Flavor: Google" "$MD/instance/attributes/$1"; }
    token() {
      curl --fail --silent --header "Metadata-Flavor: Google" "$MD/instance/service-accounts/default/token" \
        | sed -n 's/.*"access_token"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p'
    }
    secret() {
      local payload
      for _ in $(seq 1 10); do
        payload=$(curl --fail --silent --header "Authorization: Bearer $(token)" \
          "https://secretmanager.googleapis.com/v1/projects/$PROJECT_ID/secrets/$1/versions/latest:access") && {
          printf '%s' "$payload" | sed -n 's/.*"data"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | base64 -d
          return 0
        }
        sleep 6
      done
      echo "secret $1 unavailable" >&2
      return 1
    }
    report() {
      curl --fail --silent --request PUT --header "Metadata-Flavor: Google" --data "$1" \
        "$MD/instance/guest-attributes/mypasture/worker" >/dev/null || true
    }

    IMAGE=$(md worker-image)
    report "STARTING $IMAGE"
    install -d -m 0700 "$RUN"
    umask 077
    md worker-env > "$RUN/env.tmp"
    printf '\n' >> "$RUN/env.tmp"
    while IFS='=' read -r name secret_id; do
      [ -n "$name" ] || continue
      printf '%s=%s\n' "$name" "$(secret "$secret_id")" >> "$RUN/env.tmp"
    done < <(md worker-secrets; printf '\n')
    mv "$RUN/env.tmp" "$RUN/env"
    umask 022
    secret "${local.resource_prefix}-redis-ca-certificate" > "$RUN/server-ca.pem"
    chmod 0644 "$RUN/server-ca.pem"

    until docker info >/dev/null 2>&1; do sleep 2; done
    token | docker --config "$RUN/docker" login --username oauth2accesstoken --password-stdin "https://$REGISTRY" >/dev/null
    docker --config "$RUN/docker" pull "$IMAGE"
    docker rm --force mypasture-worker >/dev/null 2>&1 || true
    docker run --detach \
      --name mypasture-worker \
      --restart unless-stopped \
      --network host \
      --memory ${var.worker_vm_memory_mb}m \
      --cap-drop ALL \
      --security-opt no-new-privileges \
      --env-file "$RUN/env" \
      --env JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70" \
      --mount type=bind,source="$RUN/server-ca.pem",target=/var/run/secrets/redis/server-ca.pem,readonly \
      --log-driver gcplogs \
      --log-opt labels=role \
      --label role=mypasture-worker \
      "$IMAGE"

    for _ in $(seq 1 60); do
      if curl --fail --silent http://127.0.0.1:8080/actuator/health/readiness | grep -q '"UP"'; then
        report "UP $IMAGE"
        exit 0
      fi
      sleep 5
    done
    report "FAILED $IMAGE"
    exit 1
  EOT
  worker_vm_watcher   = <<-EOT
    #!/bin/bash
    # Restarts the worker whenever its image, environment or secret list metadata changes.
    MD=http://metadata.google.internal/computeMetadata/v1/instance/attributes
    last=""
    while true; do
      current=$(for key in worker-image worker-env worker-secrets; do
        curl --fail --silent --header "Metadata-Flavor: Google" "$MD/$key"; echo; done | sha256sum)
      if [ "$current" != "$last" ]; then
        /bin/bash /var/lib/mypasture/worker-launch.sh && last="$current" || sleep 30
      fi
      sleep 30
    done
  EOT
  worker_vm_user_data = <<-EOT
    #cloud-config
    write_files:
      - path: /var/lib/mypasture/worker-launch.sh
        permissions: "0700"
        content: |
          ${indent(6, local.worker_vm_launcher)}
      - path: /var/lib/mypasture/worker-watch.sh
        permissions: "0700"
        content: |
          ${indent(6, local.worker_vm_watcher)}
      - path: /etc/systemd/system/mypasture-worker-watch.service
        permissions: "0644"
        content: |
          [Unit]
          Description=My Pasture worker container supervisor
          Wants=network-online.target docker.service
          After=network-online.target docker.service
          [Service]
          ExecStart=/bin/bash /var/lib/mypasture/worker-watch.sh
          Restart=always
          RestartSec=10
          [Install]
          WantedBy=multi-user.target
    runcmd:
      - systemctl daemon-reload
      - systemctl start mypasture-worker-watch.service
  EOT
}

resource "google_compute_router" "worker_nat" {
  count = local.worker_vm_enabled && var.worker_nat_enabled ? 1 : 0

  project = var.project_id
  name    = "${local.resource_prefix}-router"
  region  = var.region
  network = google_compute_network.main.id
}

# The VM has no external IP; the worker reaches OpenAI and SMTP through NAT.
# Google APIs use Private Google Access and do not need it.
resource "google_compute_router_nat" "worker" {
  count = local.worker_vm_enabled && var.worker_nat_enabled ? 1 : 0

  project                            = var.project_id
  name                               = "${local.resource_prefix}-nat"
  router                             = google_compute_router.worker_nat[0].name
  region                             = var.region
  nat_ip_allocate_option             = "AUTO_ONLY"
  source_subnetwork_ip_ranges_to_nat = "LIST_OF_SUBNETWORKS"

  subnetwork {
    name                    = google_compute_subnetwork.serverless.id
    source_ip_ranges_to_nat = ["ALL_IP_RANGES"]
  }

  log_config {
    enable = true
    filter = "ERRORS_ONLY"
  }
}

resource "google_secret_manager_secret_iam_member" "worker_vm" {
  for_each = local.worker_vm_enabled ? local.worker_vm_secret_env : {}

  project   = var.project_id
  secret_id = each.value
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.redis[0].email}"
}

resource "google_artifact_registry_repository_iam_member" "worker_vm_pull" {
  count = local.worker_vm_enabled ? 1 : 0

  project    = var.project_id
  location   = var.region
  repository = google_artifact_registry_repository.backend.repository_id
  role       = "roles/artifactregistry.reader"
  member     = "serviceAccount:${google_service_account.redis[0].email}"
}

resource "google_project_iam_custom_role" "worker_vm_deployer" {
  count = local.worker_vm_enabled && var.deploy_service_account_email != "" ? 1 : 0

  project     = var.project_id
  role_id     = "mypasture${title(var.environment)}WorkerVmDeployer"
  title       = "My Pasture ${var.environment} worker VM deployer"
  description = "Update worker image metadata and read worker readiness on the Redis VM only"
  permissions = [
    "compute.instances.get",
    "compute.instances.setMetadata",
    "compute.instances.getGuestAttributes",
    "compute.zoneOperations.get",
  ]
}

resource "google_compute_instance_iam_member" "worker_vm_deployer" {
  count = local.worker_vm_enabled && var.deploy_service_account_email != "" ? 1 : 0

  project       = var.project_id
  zone          = var.redis_zone
  instance_name = google_compute_instance.redis[0].name
  role          = google_project_iam_custom_role.worker_vm_deployer[0].id
  member        = "serviceAccount:${var.deploy_service_account_email}"
}

# setMetadata on an instance with a service account requires actAs on that account.
resource "google_service_account_iam_member" "worker_vm_deployer_act_as" {
  count = local.worker_vm_enabled && var.deploy_service_account_email != "" ? 1 : 0

  service_account_id = google_service_account.redis[0].name
  role               = "roles/iam.serviceAccountUser"
  member             = "serviceAccount:${var.deploy_service_account_email}"
}
