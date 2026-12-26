-- Synthetic random-like vectors. Run on a disposable PostgreSQL instance.
\timing on
BEGIN;
CREATE TEMP TABLE vector_benchmark (id integer PRIMARY KEY, embedding vector(4096) NOT NULL);
INSERT INTO vector_benchmark
SELECT id, array_agg((sin(id * j * 0.71) + cos(j * 0.47 + id * 2.13))::real ORDER BY j)::vector
FROM generate_series(1,1000) id CROSS JOIN generate_series(1,4096) j GROUP BY id;
ANALYZE vector_benchmark;
SELECT extversion AS pgvector FROM pg_extension WHERE extname='vector';
EXPLAIN (ANALYZE, SUMMARY, COSTS OFF)
SELECT id FROM vector_benchmark ORDER BY embedding <=>
    (SELECT embedding FROM vector_benchmark WHERE id=83) LIMIT 20;
CREATE TEMP TABLE exact_top AS SELECT id FROM vector_benchmark ORDER BY embedding <=>
    (SELECT embedding FROM vector_benchmark WHERE id=83) LIMIT 20;

CREATE INDEX ON vector_benchmark USING hnsw ((binary_quantize(embedding)::bit(4096)) bit_hamming_ops);
ANALYZE vector_benchmark;
SET LOCAL enable_seqscan=off;
SET LOCAL hnsw.ef_search=100;
EXPLAIN (ANALYZE, SUMMARY, COSTS OFF)
WITH preselected AS MATERIALIZED (
    SELECT id, embedding FROM vector_benchmark ORDER BY binary_quantize(embedding)::bit(4096) <~>
        (SELECT binary_quantize(embedding)::bit(4096) FROM vector_benchmark WHERE id=83) LIMIT 80
)
SELECT id FROM preselected ORDER BY embedding <=> (SELECT embedding FROM vector_benchmark WHERE id=83) LIMIT 20;
WITH preselected AS MATERIALIZED (
    SELECT id, embedding FROM vector_benchmark ORDER BY binary_quantize(embedding)::bit(4096) <~>
        (SELECT binary_quantize(embedding)::bit(4096) FROM vector_benchmark WHERE id=83) LIMIT 80
), rescored AS (
    SELECT id FROM preselected ORDER BY embedding <=> (SELECT embedding FROM vector_benchmark WHERE id=83) LIMIT 20
)
SELECT count(*) AS common_top_20 FROM exact_top JOIN rescored USING(id);
ROLLBACK;
