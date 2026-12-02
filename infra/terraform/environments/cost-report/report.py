#!/usr/bin/env python3
"""Post yesterday's (KST) GCP cost summary from the BigQuery billing export to Slack.

Runs as a Cloud Run job with only the standard library, so the job uses a stock Python image.
"""

import base64
import datetime as dt
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

KST = dt.timezone(dt.timedelta(hours=9))
TOKEN_URL = "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
BIGQUERY = "https://bigquery.googleapis.com/bigquery/v2"
SECRET_MANAGER = "https://secretmanager.googleapis.com/v1"
EXPORT_TABLE_PREFIX = "gcp_billing_export_v1_"
MIN_LISTED_COST = 0.05
NOTE = ":information_source: Cloud Billing BigQuery 내보내기 기준. 최근 데이터는 늦게 반영되어 이후 바뀔 수 있습니다."

QUERY = """
SELECT
  CAST(DATE(usage_start_time, 'Asia/Seoul') AS STRING) AS day,
  IFNULL(project.id, '(결제 계정)') AS project,
  service.description AS service,
  SUM(cost) + SUM(IFNULL((SELECT SUM(c.amount) FROM UNNEST(credits) AS c), 0)) AS net_cost,
  ANY_VALUE(currency) AS currency
FROM `{table}`
WHERE DATE(usage_start_time, 'Asia/Seoul') BETWEEN @start AND @target
  AND _PARTITIONTIME >= TIMESTAMP(DATE_SUB(@start, INTERVAL 1 DAY))
GROUP BY day, project, service
"""


def request(method, url, token=None, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=dict(headers or {}))
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    if data is not None:
        req.add_header("Content-Type", "application/json; charset=utf-8")
    try:
        with urllib.request.urlopen(req, timeout=60) as response:
            raw = response.read()
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"{method} {url.split('?')[0]} -> {error.code}: {error.read()[:500]!r}") from None
    return json.loads(raw) if raw.strip().startswith(b"{") else raw.decode()


def access_token():
    return request("GET", TOKEN_URL, headers={"Metadata-Flavor": "Google"})["access_token"]


def slack_webhook(project, secret_id, token):
    url = f"{SECRET_MANAGER}/projects/{project}/secrets/{secret_id}/versions/latest:access"
    return base64.b64decode(request("GET", url, token)["payload"]["data"]).decode().strip()


def export_table(project, dataset, token):
    url = f"{BIGQUERY}/projects/{project}/datasets/{dataset}/tables?maxResults=1000"
    tables = [t["tableReference"]["tableId"] for t in request("GET", url, token).get("tables", [])]
    standard = sorted(t for t in tables if t.startswith(EXPORT_TABLE_PREFIX))
    return f"{project}.{dataset}.{standard[0]}" if standard else None


def run_query(project, location, table, start, target, token):
    body = {
        "query": QUERY.format(table=table),
        "useLegacySql": False,
        "location": location,
        "timeoutMs": 60000,
        "parameterMode": "NAMED",
        "queryParameters": [
            {"name": name, "parameterType": {"type": "DATE"}, "parameterValue": {"value": value.isoformat()}}
            for name, value in (("start", start), ("target", target))
        ],
    }
    result = request("POST", f"{BIGQUERY}/projects/{project}/queries", token, body)
    job = result["jobReference"]
    rows = list(result.get("rows", []))
    page = result.get("pageToken")
    while not result.get("jobComplete") or page:
        params = {"location": location, "timeoutMs": 60000}
        if page:
            params["pageToken"] = page
        url = f"{BIGQUERY}/projects/{project}/queries/{job['jobId']}?{urllib.parse.urlencode(params)}"
        result = request("GET", url, token)
        if result.get("jobComplete"):
            rows.extend(result.get("rows", []))
            page = result.get("pageToken")
    return [
        {
            "day": dt.date.fromisoformat(r["f"][0]["v"]),
            "project": r["f"][1]["v"],
            "service": r["f"][2]["v"],
            "cost": float(r["f"][3]["v"] or 0),
            "currency": r["f"][4]["v"],
        }
        for r in rows
    ]


def window(target):
    """First day to query: covers the 7 days before target and the month-to-date total."""
    return min(target - dt.timedelta(days=7), target.replace(day=1))


def money(value, currency):
    return f"{value:,.1f} {currency}"


def build_message(rows, target):
    currency = next((r["currency"] for r in rows if r["currency"]), "KRW")
    day_rows = [r for r in rows if r["day"] == target]
    total = sum(r["cost"] for r in day_rows)
    previous = [target - dt.timedelta(days=n) for n in range(1, 8)]
    average = sum(r["cost"] for r in rows if r["day"] in previous) / len(previous)
    month = sum(r["cost"] for r in rows if r["day"].year == target.year and r["day"].month == target.month)

    def grouped(key):
        sums = {}
        for r in day_rows:
            sums[r[key]] = sums.get(r[key], 0.0) + r["cost"]
        return sorted(((name, cost) for name, cost in sums.items() if abs(cost) >= MIN_LISTED_COST), key=lambda item: -item[1])

    trend = ""
    if average > 0:
        change = (total - average) / average * 100
        trend = f" ({'▲' if change >= 0 else '▼'} {abs(change):.0f}%)"
    projects = grouped("project")
    lines = [
        f":date: *GCP 일일 비용 리포트* — {target.isoformat()} (KST)",
        f":moneybag: 총 비용: *{money(total, currency)}*{trend}",
        f":bar_chart: 직전 7일 평균: {money(average, currency)}",
        f":calendar: {target.month}월 누적: {money(month, currency)}",
    ]
    if len(projects) <= 1:
        lines.append(f":building_construction: 프로젝트: {projects[0][0] if projects else '-'}")
    else:
        lines.append(":building_construction: *프로젝트별 비용*")
        lines += [f"• {name}: {money(cost, currency)}" for name, cost in projects]
    services = grouped("service")
    lines.append("*서비스별 비용*")
    lines += [f"• {name}: {money(cost, currency)}" for name, cost in services] or ["• 집계된 비용이 없습니다."]
    if not day_rows:
        lines.append(":hourglass_flowing_sand: 이 날짜의 내보내기 데이터가 아직 도착하지 않았을 수 있습니다.")
    lines.append(NOTE)
    return "\n".join(lines)


def post(webhook, text):
    request("POST", webhook, body={"text": text})


def main():
    project = os.environ["BILLING_PROJECT"]
    dataset = os.environ["BILLING_DATASET"]
    location = os.environ["BILLING_DATASET_LOCATION"]
    override = os.environ.get("REPORT_DATE", "").strip()
    target = dt.date.fromisoformat(override) if override else dt.datetime.now(KST).date() - dt.timedelta(days=1)

    token = access_token()
    webhook = slack_webhook(project, os.environ["SLACK_WEBHOOK_SECRET"], token)
    table = export_table(project, dataset, token)
    if table is None:
        post(webhook, f":warning: GCP 비용 리포트: `{project}.{dataset}`에 Billing 내보내기 테이블이 없습니다. Console에서 BigQuery 표준 사용량 비용 내보내기를 설정해 주세요.")
        print("billing export table not found", file=sys.stderr)
        return 1
    rows = run_query(project, location, table, window(target), target, token)
    post(webhook, build_message(rows, target))
    print(f"posted cost report for {target.isoformat()} from {len(rows)} rows")
    return 0


if __name__ == "__main__":
    sys.exit(main())
