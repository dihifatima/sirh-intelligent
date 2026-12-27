"""Contract tests for the Prometheus /metrics endpoint exposed by the AI service."""

import unittest

from fastapi.testclient import TestClient

from app.api import app


class MetricsEndpointTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)

    def test_metrics_endpoint_exposes_http_metrics(self):
        health = self.client.get("/health")
        self.assertEqual(health.status_code, 200)

        metrics = self.client.get("/metrics")
        self.assertEqual(metrics.status_code, 200)
        body = metrics.text
        self.assertIn("http_requests_total", body)
        self.assertIn("http_request_duration_seconds_bucket", body)
        self.assertIn('handler="/health"', body)


if __name__ == "__main__":
    unittest.main()
