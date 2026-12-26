"""Capture real models and SQL retrieval over the synthetic evaluation corpus."""

import argparse
import json
import os
import tempfile
from collections import defaultdict
from pathlib import Path
from time import perf_counter

from dotenv import dotenv_values

from app.ai_v2.ingestion import ReviewRequired, analyze_blocks, analyze_document
from app.ai_v2.metrics import provider_totals
from app.ai_v2.search import RerankRequest, VectorRequest, parse, rerank, vectors
from app.cv_mvp.pipeline import PipelineError, embed_query
from evaluation.measure import DATA


def record(mode, query, ranking, since, baseline, **diagnostics):
    calls, metered, cost = provider_totals()
    return {
        "mode": mode, "query": query, "ranked": ranking,
        "latency_ms": (perf_counter() - since) * 1000, "provider_calls": calls - baseline[0],
        "cost_usd": cost - baseline[2] if calls - baseline[0] == metered - baseline[1] else None,
        **diagnostics,
    }


def blocks_for(fixture):
    return [{"id": index, "pages": [1], "docling_ref": f"#/fixture/{index}", "text": line}
            for index, line in enumerate(fixture["lines"], 1)]


def index(conn, fixture, result):
    from psycopg.types.json import Jsonb

    structured = result["structured_profile"]
    derived = result["derived"]
    vectors = [result["profile_embedding"], *[item["embedding"] for item in result["experiences"]]]
    candidate_id = conn.execute("INSERT INTO candidates DEFAULT VALUES RETURNING id").fetchone()[0]
    conn.execute("""
        INSERT INTO ai_v2.profiles(candidate_id,profile,blocks,legacy_projection,derived,search_text,profile_embedding,
            pipeline_version,rules_version,prompt_version,extraction_model,embedding_model)
        VALUES (%s,%s,%s,%s,%s,to_tsvector('simple',%s),%s::vector,%s,%s,%s,%s,%s)
        """, (candidate_id, Jsonb(structured), Jsonb(result["blocks"]), Jsonb(result["profile"]), Jsonb(derived),
              result["search_text"], json.dumps(vectors[0]), result["pipeline_version"], derived["rules_version"],
              result["prompt_version"], result["extraction_model"], result["embedding_model"]))
    for order, item in enumerate(result["experiences"]):
        conn.execute("INSERT INTO ai_v2.experiences VALUES (%s,%s,%s,%s::vector)",
                     (candidate_id, order, Jsonb(item["experience"]), json.dumps(vectors[order + 1])))
    for link in result["entities"]:
        canon = link["key"]
        if canon is None:
            continue
        entity_id = conn.execute("""
            INSERT INTO ai_v2.entities(kind,canonical_key,label) VALUES (%s,%s,%s)
            ON CONFLICT(kind,canonical_key) DO UPDATE SET label=excluded.label RETURNING id
            """, (link["kind"], canon, link["canonical"])).fetchone()[0]
        conn.execute("""
            INSERT INTO ai_v2.entity_links(candidate_id,entity_id,kind,raw_label,raw_key,provenance,method)
            VALUES (%s,%s,%s,%s,%s,%s,%s)
            """, (candidate_id, entity_id, link["kind"], link["raw"], link["raw_key"], Jsonb(link["provenance"]),
                  link["method"]))
    return candidate_id, {
        "id": candidate_id, "fixture": fixture["id"], "profile": structured, "blocks": result["blocks"],
        "derived": derived, "legacy": result["profile"],
        "entities": [{**link, "keys": [link["key"], link["raw_key"]]} for link in result["entities"] if link["key"]],
    }


def vector_lists(conn, ids, vector):
    vector = json.dumps(vector)
    for sql in ("""
        SELECT candidate_id FROM ai_v2.profiles WHERE candidate_id=ANY(%s)
        ORDER BY profile_embedding <=> %s::vector,candidate_id LIMIT 40
        """, """
        SELECT candidate_id FROM ai_v2.experiences WHERE candidate_id=ANY(%s)
        GROUP BY candidate_id ORDER BY min(embedding <=> %s::vector),candidate_id LIMIT 40
        """):
        yield [row[0] for row in conn.execute(sql, (ids, vector))]


def fuse(lists):
    scores = defaultdict(float)
    for ranking in lists:
        for index, item in enumerate(ranking, 1):
            scores[item] += 1 / (60 + index)
    return sorted(scores, key=lambda item: (-scores[item], item))[:40]


def run_query(conn, query, indexed, extraction_accuracy):
    from psycopg.types.json import Jsonb

    text, query_id = query["text"], query["id"]
    baseline, start = provider_totals(), perf_counter()
    draft = parse(text)
    requirements = draft["requirements"]
    ids = list(indexed)
    flags = defaultdict(dict)
    for cid, rid, status in conn.execute("""
        SELECT p.candidate_id,c.value->>'id',ai_v2.filter_status(p,c.value)
        FROM ai_v2.profiles p CROSS JOIN jsonb_array_elements(%s) c
        WHERE p.candidate_id=ANY(%s) AND c.value->>'kind'<>'semantic'
        """, (Jsonb(requirements), ids)):
        flags[cid][rid] = status
    mandatory = {item["id"] for item in requirements if item["importance"] == "mandatory"}
    eligible = [] if draft["needs_clarification"] else [
        cid for cid in ids if not any(flags[cid].get(rid) == "MISSING" for rid in mandatory)
    ]

    def labels(results):
        return [indexed[cid]["fixture"] for cid in results]

    parser_time = perf_counter() - start
    parser_totals = tuple(after - before for before, after in zip(baseline, provider_totals(), strict=True))
    diagnostics = {"passed_filters": labels(eligible), "extraction_accuracy": extraction_accuracy}
    yielded = []
    for mode in ("keyword", "semantic", "hybrid", "hybrid_hyde", "hybrid_hyde_rerank"):
        mode_start = perf_counter() - parser_time
        mode_baseline = tuple(total - used for total, used in zip(provider_totals(), parser_totals, strict=True))
        if not eligible:
            yielded.append(record(mode, query_id, [], mode_start, mode_baseline, **diagnostics))
            continue
        keyword = [] if mode == "semantic" else [row[0] for row in conn.execute("""
            SELECT candidate_id FROM ai_v2.profiles CROSS JOIN websearch_to_tsquery('simple', %s) keywords
            WHERE candidate_id=ANY(%s) AND search_text @@ keywords
            ORDER BY ts_rank_cd(search_text,keywords) DESC,candidate_id LIMIT 40
            """, (text, eligible))]
        use_hyde = mode in {"hybrid_hyde", "hybrid_hyde_rerank"}
        rankings = [keyword] if mode != "semantic" else []
        if mode != "keyword":
            request = VectorRequest(query=text, semantic_intent=draft["semantic_intent"], hyde=use_hyde)
            vector_result = vectors(request)
            if use_hyde and vector_result["hyde_degraded"]:
                yielded.append(record(mode, query_id, [], mode_start, mode_baseline,
                                      available=False, cause="hyde_degraded", **diagnostics))
                continue
            for vector in vector_result["vectors"]:
                rankings.extend(vector_lists(conn, eligible, vector))
        ranked = fuse(rankings)
        if mode != "hybrid_hyde_rerank":
            yielded.append(record(mode, query_id, labels(ranked), mode_start, mode_baseline, **diagnostics))
            continue
        verdicts = rerank(RerankRequest(requirements=requirements,
            candidates=[{**indexed[cid], "filters": flags[cid]} for cid in ranked]))
        verdicts.sort(key=lambda item: (-item["rerankingScore"], ranked.index(item["id"])))
        judged = [
            {"id": indexed[item["id"]]["fixture"], "score": item["rerankingScore"],
             "all_mandatory_met": bool(mandatory) and all(req["verdict"] == "MET" for req in item["requirements"]
                                                        if req["requirement_id"] in mandatory)}
            for item in verdicts
        ]
        refs = [(item["id"], ref) for item in verdicts for assessment in item["requirements"]
                for ref in assessment["supporting_passages"]]
        evidence_accuracy = sum(any(
            ref["quote"] in block["text"] and block["pages"] == ref["pages"] and block["id"] in ref["block_ids"]
            for block in indexed[cid]["blocks"]
        ) for cid, ref in refs) / len(refs) if refs else None
        yielded.append(record(mode, query_id,
                              labels([item["id"] for item in verdicts if item["finalStatus"] == "matched"]),
                              mode_start, mode_baseline, assessed=judged, evidence_accuracy=evidence_accuracy,
                              **diagnostics))
    return yielded


def capture(args):
    import psycopg

    data = json.loads(DATA.read_text(encoding="utf-8"))
    runs = []
    with psycopg.connect(os.environ["SIRH_AI_EVAL_DSN"]) as conn:
        if conn.execute("SELECT current_database()").fetchone()[0] != "sirh_ai_eval" or conn.execute(
            "SELECT EXISTS (SELECT FROM candidates)"
        ).fetchone()[0]:
            raise SystemExit("Evaluation requires the empty, migrated synthetic database sirh_ai_eval")
        for split in dict.fromkeys(query["split"] for query in data["queries"] if not args.split or query["split"] == args.split):
            indexed = {}
            correct = expected = 0
            for fixture in (item for item in data["profiles"] if item["split"] == split):
                expected += len(fixture["skills"])
                try:
                    if fixture["category"] == "scanned" and args.scanned_pdf:
                        with tempfile.TemporaryDirectory() as work:
                            result = analyze_document(args.scanned_pdf.resolve(), Path(work))
                    else:
                        result = analyze_blocks(blocks_for(fixture))
                except ReviewRequired:
                    continue
                identifier, candidate = index(conn, fixture, result)
                indexed[identifier] = candidate
                actual = {item["canonical"] for item in candidate["derived"]["normalized_skills"]}
                correct += len(actual & set(fixture["skills"]))
            if not indexed:
                raise PipelineError("No evaluation CV passed structured extraction")
            for query in (item for item in data["queries"] if item["split"] == split):
                runs.extend(run_query(conn, query, indexed, correct / expected))
        conn.rollback()
    args.output.write_text(json.dumps(runs, indent=2, ensure_ascii=False), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", action="store_true", help="Check Qwen on one synthetic query")
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--split", choices=("tuning", "test"))
    parser.add_argument("--output", type=Path, default=Path("observed-runs.json"))
    parser.add_argument("--scanned-pdf", type=Path)
    args = parser.parse_args()
    if args.env_file and not os.getenv("OPENROUTER_API_KEY"):
        key = dotenv_values(args.env_file, interpolate=False).get("OPENROUTER_API_KEY")
        if key:
            os.environ["OPENROUTER_API_KEY"] = key
    try:
        if args.probe:
            result = embed_query("Synthetic evaluation: Python API developer")
            print(f"Qwen returned {len(result)} dimensions")
        else:
            capture(args)
    except PipelineError as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
