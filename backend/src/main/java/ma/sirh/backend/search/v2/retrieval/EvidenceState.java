package ma.sirh.backend.search.v2.retrieval;

import java.util.Collection;

/**
 * Three-valued evidence state for structured STEP 06 SQL retrieval.
 *
 * <p>Implements Kleene strong three-valued logic without SQL NULL truthiness:
 * <ul>
 *   <li>AND: CONTRADICTED if any input is CONTRADICTED, SUPPORTED if all are SUPPORTED, else UNKNOWN.</li>
 *   <li>OR:  SUPPORTED if any input is SUPPORTED, CONTRADICTED if all are CONTRADICTED, else UNKNOWN.</li>
 * </ul>
 * </p>
 */
public enum EvidenceState {
    SUPPORTED("S"),
    UNKNOWN("U"),
    CONTRADICTED("C");

    private final String code;

    EvidenceState(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static EvidenceState fromCode(String code) {
        if ("S".equals(code)) return SUPPORTED;
        if ("U".equals(code)) return UNKNOWN;
        if ("C".equals(code)) return CONTRADICTED;
        throw new IllegalArgumentException("Unknown evidence state code: " + code);
    }

    public static EvidenceState and(EvidenceState a, EvidenceState b) {
        if (a == CONTRADICTED || b == CONTRADICTED) return CONTRADICTED;
        if (a == SUPPORTED && b == SUPPORTED) return SUPPORTED;
        return UNKNOWN;
    }

    public static EvidenceState or(EvidenceState a, EvidenceState b) {
        if (a == SUPPORTED || b == SUPPORTED) return SUPPORTED;
        if (a == CONTRADICTED && b == CONTRADICTED) return CONTRADICTED;
        return UNKNOWN;
    }

    public static EvidenceState andAll(Collection<EvidenceState> states) {
        if (states == null || states.isEmpty()) {
            throw new IllegalArgumentException("AND requires at least one state");
        }
        EvidenceState acc = SUPPORTED;
        for (EvidenceState state : states) {
            acc = and(acc, state);
        }
        return acc;
    }

    public static EvidenceState orAll(Collection<EvidenceState> states) {
        if (states == null || states.isEmpty()) {
            throw new IllegalArgumentException("OR requires at least one state");
        }
        EvidenceState acc = CONTRADICTED;
        for (EvidenceState state : states) {
            acc = or(acc, state);
        }
        return acc;
    }
}
