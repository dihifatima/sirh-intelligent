package ma.sirh.backend.search.v2.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic candidate-level UNION and Reciprocal Rank Fusion (RRF) engine.
 *
 * <p>Deduplicates each ranked source by first occurrence before applying source
 * window depth, assigns contiguous 1-based source ranks, computes full double
 * precision {@code 1.0 / (k + sqlRank) + 1.0 / (k + semanticRank)}, sorts by
 * {@code rrfScore DESC, candidateId ASC}, and assigns contiguous 1-based positions.</p>
 */
public final class ReciprocalRankFusion {
    private ReciprocalRankFusion() {}

    public record FusedRank(
            long candidateId,
            Integer sqlRank,
            Integer semanticRank,
            double sqlContribution,
            double semanticContribution,
            double rrfScore,
            int position) {}

    public record FusionOutput(
            List<FusedRank> items,
            int sqlUniqueBeforeWindow,
            int sqlWindowReturned,
            boolean sqlTruncated,
            int semanticUniqueBeforeWindow,
            int semanticWindowReturned,
            boolean semanticTruncated,
            int unionSize,
            int rrfK) {}

    public static FusionOutput fuse(
            List<Long> sqlOrderedIds,
            List<Long> semanticOrderedIds,
            int k,
            int sqlWindow,
            int semanticWindow) {
        if (k < 1) {
            throw new IllegalArgumentException("RRF k must be >= 1");
        }
        if (sqlWindow < 1 || semanticWindow < 1) {
            throw new IllegalArgumentException("Source windows must be >= 1");
        }
        List<Long> dedupSql = deduplicateFirstOccurrence(sqlOrderedIds);
        List<Long> dedupSem = deduplicateFirstOccurrence(semanticOrderedIds);

        boolean sqlTruncated = dedupSql.size() > sqlWindow;
        boolean semTruncated = dedupSem.size() > semanticWindow;

        List<Long> windowedSql = sqlTruncated ? dedupSql.subList(0, sqlWindow) : dedupSql;
        List<Long> windowedSem = semTruncated ? dedupSem.subList(0, semanticWindow) : dedupSem;

        Map<Long, Integer> sqlRanks = new LinkedHashMap<>();
        for (int i = 0; i < windowedSql.size(); i++) {
            sqlRanks.put(windowedSql.get(i), i + 1);
        }
        Map<Long, Integer> semRanks = new LinkedHashMap<>();
        for (int i = 0; i < windowedSem.size(); i++) {
            semRanks.put(windowedSem.get(i), i + 1);
        }

        // Candidate-level UNION preserving all distinct IDs from either source.
        Map<Long, double[]> union = new LinkedHashMap<>();
        for (Long cid : windowedSql) {
            union.put(cid, null);
        }
        for (Long cid : windowedSem) {
            union.putIfAbsent(cid, null);
        }

        List<FusedRank> scored = new ArrayList<>(union.size());
        for (Long cid : union.keySet()) {
            Integer sqlRank = sqlRanks.get(cid);
            Integer semRank = semRanks.get(cid);
            double sqlContrib = sqlRank == null ? 0.0 : 1.0 / (k + sqlRank);
            double semContrib = semRank == null ? 0.0 : 1.0 / (k + semRank);
            double total = sqlContrib + semContrib;
            scored.add(new FusedRank(cid, sqlRank, semRank, sqlContrib, semContrib, total, 0));
        }

        scored.sort(Comparator.comparingDouble(FusedRank::rrfScore).reversed()
                .thenComparingLong(FusedRank::candidateId));

        List<FusedRank> positioned = new ArrayList<>(scored.size());
        for (int i = 0; i < scored.size(); i++) {
            FusedRank raw = scored.get(i);
            positioned.add(new FusedRank(
                    raw.candidateId(),
                    raw.sqlRank(),
                    raw.semanticRank(),
                    raw.sqlContribution(),
                    raw.semanticContribution(),
                    raw.rrfScore(),
                    i + 1));
        }

        return new FusionOutput(
                List.copyOf(positioned),
                dedupSql.size(),
                windowedSql.size(),
                sqlTruncated,
                dedupSem.size(),
                windowedSem.size(),
                semTruncated,
                positioned.size(),
                k);
    }

    public static <T> List<T> slicePage(List<T> items, int page, int size) {
        if (page < 0 || size < 1) {
            throw new IllegalArgumentException("Invalid pagination parameters");
        }
        long start = (long) page * size;
        if (start >= items.size()) {
            return List.of();
        }
        int end = (int) Math.min(start + size, items.size());
        return List.copyOf(items.subList((int) start, end));
    }

    private static List<Long> deduplicateFirstOccurrence(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Map<Long, Boolean> seen = new LinkedHashMap<>();
        for (Long id : ids) {
            if (id != null) {
                seen.putIfAbsent(id, Boolean.TRUE);
            }
        }
        return new ArrayList<>(seen.keySet());
    }
}
