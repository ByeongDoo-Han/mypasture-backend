import datetime as dt
import unittest

from report import build_message, window

TARGET = dt.date(2026, 12, 1)


def row(day, cost, service="Compute Engine", project="my-pasture"):
    return {"day": day, "project": project, "service": service, "cost": cost, "currency": "KRW"}


class WindowTests(unittest.TestCase):
    def test_covers_previous_week_across_month_start(self):
        self.assertEqual(window(TARGET), dt.date(2026, 11, 24))

    def test_covers_month_to_date_late_in_month(self):
        self.assertEqual(window(dt.date(2026, 12, 20)), dt.date(2026, 12, 1))


class BuildMessageTests(unittest.TestCase):
    def test_summarizes_day_average_month_and_services(self):
        rows = [
            row(TARGET, 1438.0),
            row(TARGET, 38.5, "Cloud Storage"),
            row(TARGET, 0.01, "Networking"),
        ] + [row(TARGET - dt.timedelta(days=n), 2000.0) for n in range(1, 8)]
        text = build_message(rows, TARGET)
        self.assertIn("2026-12-01 (KST)", text)
        self.assertIn("총 비용: *1,476.5 KRW* (▼ 26%)", text)
        self.assertIn("직전 7일 평균: 2,000.0 KRW", text)
        self.assertIn("12월 누적: 1,476.5 KRW", text)
        self.assertIn("프로젝트: my-pasture", text)
        self.assertLess(text.index("Compute Engine"), text.index("Cloud Storage"))
        self.assertNotIn("Networking", text)

    def test_lists_projects_when_several_are_billed(self):
        rows = [row(TARGET, 10.0), row(TARGET, 5.0, project="other")]
        text = build_message(rows, TARGET)
        self.assertIn("*프로젝트별 비용*", text)
        self.assertIn("• other: 5.0 KRW", text)

    def test_credits_netting_to_zero_and_missing_day_are_explained(self):
        text = build_message([row(TARGET - dt.timedelta(days=1), 100.0)], TARGET)
        self.assertIn("총 비용: *0.0 KRW*", text)
        self.assertIn("집계된 비용이 없습니다", text)
        self.assertIn("아직 도착하지 않았을 수 있습니다", text)


if __name__ == "__main__":
    unittest.main()
