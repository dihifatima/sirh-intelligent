from collections import Counter
from threading import Lock

from fastapi import Response

BUCKETS = (0.1, 0.5, 1, 2, 5, 10, 30, 60, 120, 300)
lock = Lock()
requests = Counter()
durations = Counter()
duration_counts = Counter()
histogram = Counter()
provider_calls = Counter()
provider_cost = Counter()
provider_metered = Counter()


def observe(stage: str, outcome: str, seconds: float) -> None:
    with lock:
        requests[stage, outcome] += 1
        durations[stage] += seconds
        duration_counts[stage] += 1
        for limit in BUCKETS:
            histogram[stage, limit] += seconds <= limit


def record_provider(kind: str, cost: float | None = None, *, attempted: bool = False) -> None:
    with lock:
        if attempted:
            provider_calls[kind] += 1
        if type(cost) in (float, int) and 0 <= cost < float("inf"):
            provider_cost[kind] += cost
            provider_metered[kind] += 1


def provider_totals() -> tuple[int, int, float]:
    with lock:
        return sum(provider_calls.values()), sum(provider_metered.values()), sum(provider_cost.values())


def metrics() -> Response:
    lines = ["# TYPE sirh_ai_requests_total counter", "# TYPE sirh_ai_duration_seconds histogram"]
    with lock:
        for (stage, outcome), count in sorted(requests.items()):
            lines.append(f'sirh_ai_requests_total{{stage="{stage}",outcome="{outcome}"}} {count}')
        for stage, count in sorted(duration_counts.items()):
            for limit in BUCKETS:
                lines.append(f'sirh_ai_duration_seconds_bucket{{stage="{stage}",le="{limit}"}} {histogram[stage, limit]}')
            lines.extend([f'sirh_ai_duration_seconds_bucket{{stage="{stage}",le="+Inf"}} {count}',
                          f'sirh_ai_duration_seconds_count{{stage="{stage}"}} {count}',
                          f'sirh_ai_duration_seconds_sum{{stage="{stage}"}} {durations[stage]}'])
        for kind, count in sorted(provider_calls.items()):
            lines.extend([f'sirh_ai_provider_calls_total{{kind="{kind}"}} {count}',
                          f'sirh_ai_provider_metered_calls_total{{kind="{kind}"}} {provider_metered[kind]}',
                          f'sirh_ai_provider_cost_usd_total{{kind="{kind}"}} {provider_cost[kind]}'])
    return Response("\n".join(lines) + "\n", media_type="text/plain; version=0.0.4")
