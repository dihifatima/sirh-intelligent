"""Score relevance labels against actual search runs or a local keyword baseline."""

import argparse
import json
import math
import re
import statistics
import unicodedata
from collections import defaultdict
from pathlib import Path
from time import perf_counter

DATA = Path(__file__).with_name("synthetic.json")
MODES = ("keyword", "semantic", "hybrid", "hybrid_hyde", "hybrid_hyde_rerank")
STOP = {"a", "au", "aux", "le", "la", "les", "de", "des", "du", "et", "en", "avec", "and", "of", "in", "for",
        "obligatoire", "obligatoires", "requis", "exige", "recherche", "demande"}


def terms(value):
    plain = "".join(char for char in unicodedata.normalize("NFKD", value.casefold())
                    if not unicodedata.combining(char))
    return set(re.findall(r"[a-z0-9+#]+", plain)) - STOP


def keyword(data):
    runs = []
    documents = {row["id"]: terms(" ".join(row["lines"])) for row in data["profiles"]}
    for query in data["queries"]:
        started = perf_counter()
        tokens = terms(query["text"])
        ranks = sorted(
            ((-len(tokens & documents[item["id"]]), item["id"]) for item in data["profiles"]
             if item["split"] == query["split"]),
        )
        runs.append({"mode": "keyword", "query": query["id"], "ranked": [idx for score, idx in ranks if score < 0],
                     "latency_ms": (perf_counter() - started) * 1000, "provider_calls": 0, "cost_usd": 0})
    return runs


def average(values):
    return statistics.mean(values) if values else None


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1] if values else None


def report(data, runs, k):
    queries = {query["id"]: query for query in data["queries"]}
    groups = defaultdict(list)
    seen = set()
    for run in runs:
        query = queries[run["query"]]
        mode = run["mode"]
        identity = (mode, query["id"])
        if mode not in MODES or identity in seen:
            raise ValueError(f"Duplicate or unknown mode: {identity}")
        seen.add(identity)
        if not run.get("available", True):
            continue
        ranked = list(dict.fromkeys(run["ranked"]))[:k]
        expected = set(query["relevant"])
        allowed = {item["id"] for item in data["profiles"] if item["split"] == query["split"]}
        if not set(ranked) <= allowed:
            raise ValueError(f"Candidate outside query split: {identity}")
        hits = [idx for idx, candidate in enumerate(ranked, 1) if candidate in expected]
        dcg = sum(1 / math.log2(idx + 1) for idx in hits)
        ideal = sum(1 / math.log2(idx + 1) for idx in range(1, min(k, len(expected)) + 1))
        precision = len(hits) / k
        recall = len(hits) / len(expected) if expected else None
        missing_profiles = {item["id"] for item in data["profiles"] if item["category"] == "incomplete"}
        approved = run.get("passed_filters")
        metrics = {
            "precision_at_k": precision, "recall_at_k": recall, "ndcg_at_k": dcg / ideal if ideal else None,
            "mrr_at_k": (1 / hits[0] if hits else 0) if expected else None,
            "f1_at_k": ((2 * precision * recall / (precision + recall)) if precision and recall else 0) if expected else None,
            "no_candidate_correct": int(not ranked) if not expected else None,
            "filter_false_negative_rate": len(expected - set(approved)) / len(expected)
            if approved is not None and expected else None,
            "incomplete_recall_at_k": len(set(ranked) & expected & missing_profiles) / len(expected & missing_profiles)
            if expected & missing_profiles else None,
            "extraction_accuracy": run.get("extraction_accuracy"),
            "evidence_accuracy": run.get("evidence_accuracy"),
            **{field: run.get(field) for field in ("latency_ms", "provider_calls", "cost_usd")},
        }
        for kind in ("all", query["kind"]):
            groups[query["split"], mode, kind].append(metrics)
    result = {}
    for (split, mode, kind), rows in sorted(groups.items()):
        cells = {metric: [row[metric] for row in rows if row[metric] is not None] for metric in rows[0]}
        result[f"{split}/{mode}/{kind}"] = {
            "n": len(rows), **{metric: average(values) for metric, values in cells.items()},
            "latency_p95_ms": percentile(cells["latency_ms"], 0.95),
        }
    return result


def calibrate(data, runs):
    gold = {query["id"]: set(query["relevant"]) for query in data["queries"] if query["split"] == "tuning"}
    rows = [(candidate["score"], candidate["all_mandatory_met"], candidate["id"] in gold[run["query"]])
            for run in runs if run["mode"] == "hybrid_hyde_rerank" and run["query"] in gold
            for candidate in run.get("assessed", [])]
    if not rows or not any(target for _, _, target in rows) or not any(not target for _, _, target in rows):
        raise ValueError("Calibration requires real reranking observations and both classes on the tuning split")

    def f1(threshold):
        tp = fp = fn = 0
        for score, all_met, target in rows:
            accepted = all_met and score >= threshold
            tp += accepted and target
            fp += accepted and not target
            fn += not accepted and target
        return 2 * tp / (2 * tp + fp + fn), -fp

    return max({0.0, 1.0, *(score for score, _, _ in rows)}, key=lambda value: (*f1(value), value))


def log_mlflow(results, k):
    import mlflow

    mlflow.set_experiment("sirh-ai-v2")
    with mlflow.start_run():
        mlflow.log_param("k", k)
        for label, measurements in results.items():
            mlflow.log_metrics({f"{label}/{key}": value for key, value in measurements.items() if value is not None})


def adjustment_predictions(runs, data, threshold):
    tuning_ids = {query["id"] for query in data["queries"] if query["split"] == "tuning"}
    return [
        {**run, "ranked": [row["id"] for row in run.get("assessed", [])
                           if row["all_mandatory_met"] and row["score"] >= threshold]}
        if run["mode"] == "hybrid_hyde_rerank" and run["query"] in tuning_ids else run
        for run in runs
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runs", type=Path, help="JSON list of observed rankings, one per mode and query ID")
    parser.add_argument("--k", type=int, default=3)
    parser.add_argument("--calibrate", action="store_true")
    parser.add_argument("--mlflow", action="store_true")
    args = parser.parse_args()
    if args.k < 1:
        parser.error("--k must be positive")
    data = json.loads(DATA.read_text(encoding="utf-8"))
    runs = json.loads(args.runs.read_text(encoding="utf-8")) if args.runs else keyword(data)
    if args.calibrate:
        threshold = calibrate(data, runs)
        results = report(data, adjustment_predictions(runs, data, threshold), args.k)
        results["tuning_threshold"] = threshold
    else:
        results = report(data, runs, args.k)
    if args.mlflow:
        log_mlflow({name: value for name, value in results.items() if isinstance(value, dict)}, args.k)
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main()
