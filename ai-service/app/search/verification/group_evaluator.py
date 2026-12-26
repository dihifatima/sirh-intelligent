"""Exact 3-valued AND/OR group evaluation, shared-activity binding, and AI short-circuiting.

Implements the exact completed-evidence truth table:
- AND: ``not_established`` if any input is ``not_established``; ``satisfied`` if all
  inputs are ``satisfied``; otherwise ``uncertain``.
- OR:  ``satisfied`` if any input is ``satisfied``; ``not_established`` if all inputs
  are ``not_established``; otherwise ``uncertain``.
- Candidate final status from mandatory GROUPS:
  * all ``satisfied`` -> ``matched``
  * zero ``not_established``, >=1 ``uncertain`` -> ``needs_review``
  * >=1 ``satisfied`` and >=1 ``not_established`` -> ``partial_match``
  * zero ``satisfied`` and >=1 ``not_established`` -> ``not_matched``
"""

from __future__ import annotations

from dataclasses import dataclass

from app.search.planning.schemas import (
    PlanGroupV2,
    SearchPlanV2,
    SharedActivityConstraintV2,
)

from .schemas import (
    AtomVerdict,
    AtomVerificationResultV2,
    BranchVerificationV2,
    CandidateFinalStatus,
    GroupVerificationV2,
    SharedActivityVerificationV2,
)


def eval_and(verdicts: list[AtomVerdict]) -> AtomVerdict:
    """Kleene strong 3-valued conjunction over completed verdicts."""
    if not verdicts:
        raise ValueError("AND requires at least one verdict.")
    if any(v == "not_established" for v in verdicts):
        return "not_established"
    if all(v == "satisfied" for v in verdicts):
        return "satisfied"
    return "uncertain"


def eval_or(verdicts: list[AtomVerdict]) -> AtomVerdict:
    """Kleene strong 3-valued disjunction over completed verdicts."""
    if not verdicts:
        raise ValueError("OR requires at least one verdict.")
    if any(v == "satisfied" for v in verdicts):
        return "satisfied"
    if all(v == "not_established" for v in verdicts):
        return "not_established"
    return "uncertain"


def derive_final_status_from_groups(group_verdicts: list[AtomVerdict]) -> CandidateFinalStatus:
    """Derive candidate final status strictly from mandatory GROUP verdicts."""
    if not group_verdicts:
        raise ValueError("At least one mandatory group verdict is required.")
    if all(v == "satisfied" for v in group_verdicts):
        return "matched"
    has_failed = any(v == "not_established" for v in group_verdicts)
    if not has_failed:
        return "needs_review"
    has_satisfied = any(v == "satisfied" for v in group_verdicts)
    return "partial_match" if has_satisfied else "not_matched"


def _branch_constraints(
    branch_atom_ids: list[str],
    constraints: list[SharedActivityConstraintV2],
) -> list[SharedActivityConstraintV2]:
    branch_set = set(branch_atom_ids)
    return [c for c in constraints if set(c.atom_ids).issubset(branch_set)]


@dataclass(frozen=True)
class AiRoutingDecision:
    """Decision-relevant unresolved atoms to send in one batched LLM completion."""

    required_ai_atom_ids: list[str]
    preference_ai_atom_ids: list[str]
    skipped_short_circuit_atom_ids: set[str]
    unassessed_preference_atom_ids: set[str]
    candidate_already_disqualified: bool
    status_decidable_without_ai: bool


def plan_ai_atom_routing(
    plan: SearchPlanV2,
    deterministic_verdicts: dict[str, AtomVerdict | None],
    pending_ai_atoms: set[str],
    shared_verdicts: dict[str, AtomVerdict | None],
) -> AiRoutingDecision:
    """Determine the minimal set of decision-relevant atoms that genuinely need AI review.

    Short-circuit rules:
    1. A branch containing any ``not_established`` atom or shared-activity constraint is
       already ``not_established`` -> no AI call needed for other atoms in that branch.
    2. An OR group containing any already-``satisfied`` branch is already ``satisfied`` ->
       no AI call needed for alternative branches in that group (V23).
    3. Reused atoms needed by another unsettled group are ALWAYS retained (V25).
    4. Optional preference atoms NEVER trigger a paid AI call on their own (V26); they
       are bundled ONLY when a required group already requires an AI call AND the
       candidate is not already disqualified by a failed mandatory group.
    5. If one mandatory group is already ``not_established`` and another is already
       ``satisfied``, the final status is already decidably ``partial_match`` -> skip
       avoidable AI calls on remaining unresolved groups! If zero mandatory groups are
       ``satisfied``, retain unresolved required groups so ``partial_match`` vs
       ``not_matched`` remains decidable (or report ``incomplete`` if no AI budget).
    """
    if not pending_ai_atoms:
        return AiRoutingDecision(
            required_ai_atom_ids=[],
            preference_ai_atom_ids=[],
            skipped_short_circuit_atom_ids=set(),
            unassessed_preference_atom_ids=set(),
            candidate_already_disqualified=False,
            status_decidable_without_ai=True,
        )

    def _eval_partial_branch(branch_atoms: list[str]) -> tuple[AtomVerdict | None, set[str]]:
        """Return (settled_verdict_or_none, pending_atoms_in_branch)."""
        pending: set[str] = set()
        settled: list[AtomVerdict] = []

        for aid in branch_atoms:
            if aid in pending_ai_atoms:
                pending.add(aid)
            else:
                verdict = deterministic_verdicts.get(aid)
                if verdict == "not_established":
                    return "not_established", set()
                if verdict is not None:
                    settled.append(verdict)

        for sa in _branch_constraints(branch_atoms, plan.shared_activity_constraints):
            sa_verdict = shared_verdicts.get(sa.id)
            if sa_verdict == "not_established":
                return "not_established", set()
            if sa_verdict is not None:
                settled.append(sa_verdict)

        if pending:
            return None, pending
        return eval_and(settled), set()

    def _eval_partial_group(group: PlanGroupV2) -> tuple[AtomVerdict | None, set[str]]:
        needed_in_group: set[str] = set()
        settled_branches: list[AtomVerdict] = []
        has_open_branch = False

        for branch in group.any_of:
            b_verdict, b_pending = _eval_partial_branch(branch.all_of)
            if b_verdict == "satisfied":
                return "satisfied", set()
            if b_verdict is None:
                has_open_branch = True
                needed_in_group.update(b_pending)
            else:
                settled_branches.append(b_verdict)

        if has_open_branch:
            return None, needed_in_group
        return eval_or(settled_branches), set()

    req_settled_satisfied = 0
    req_settled_failed = 0
    needed_required: set[str] = set()
    req_open_groups = 0

    for group in plan.required_groups:
        g_verdict, g_pending = _eval_partial_group(group)
        if g_verdict == "satisfied":
            req_settled_satisfied += 1
        elif g_verdict == "not_established":
            req_settled_failed += 1
        elif g_verdict is None:
            req_open_groups += 1
            needed_required.update(g_pending)

    candidate_disqualified = req_settled_failed > 0

    # If at least one mandatory group is satisfied AND at least one is not_established,
    # final status is ALREADY decidably partial_match -> no AI needed at all!
    if candidate_disqualified and req_settled_satisfied > 0:
        needed_required = set()
        status_decidable = True
    else:
        status_decidable = req_open_groups == 0

    # Check preference groups: never spend a call solely for preferences,
    # and never spend preference work if candidate is already disqualified.
    needed_pref: set[str] = set()
    all_pref_pending: set[str] = set()
    for group in plan.preference_groups:
        g_verdict, g_pending = _eval_partial_group(group)
        if g_verdict is None:
            all_pref_pending.update(g_pending)
            if needed_required and not candidate_disqualified:
                needed_pref.update(g_pending)

    # Preserve canonical atom ordering from plan.atoms
    ordered_atom_ids = [atom.id for atom in plan.atoms]
    required_ai_list = [aid for aid in ordered_atom_ids if aid in needed_required]
    preference_ai_list = [
        aid for aid in ordered_atom_ids if aid in needed_pref and aid not in needed_required
    ]
    selected_for_ai = set(required_ai_list) | set(preference_ai_list)

    # Classify every remaining pending_ai atom cleanly without conflating with negative verdicts.
    unassessed_pref = {
        aid for aid in (all_pref_pending - selected_for_ai) if aid not in needed_required
    }
    skipped_short_circuit = pending_ai_atoms - selected_for_ai - unassessed_pref

    return AiRoutingDecision(
        required_ai_atom_ids=required_ai_list,
        preference_ai_atom_ids=preference_ai_list,
        skipped_short_circuit_atom_ids=skipped_short_circuit,
        unassessed_preference_atom_ids=unassessed_pref,
        candidate_already_disqualified=candidate_disqualified,
        status_decidable_without_ai=status_decidable,
    )


def evaluate_shared_activity_constraint(
    constraint: SharedActivityConstraintV2,
    per_activity_atom_verdicts: dict[str, dict[str, AtomVerdict]],
    activity_kinds_by_id: dict[str, str],
    atom_results_by_id: dict[str, AtomVerificationResultV2],
    query_language: str,
) -> SharedActivityVerificationV2:
    """Evaluate a shared-activity constraint strictly per candidate activity (V15, V16).

    Requires at least one single eligible activity where ALL linked atoms are satisfied.
    Two individually satisfied atoms on different projects never satisfy the binding.
    """
    allowed_kinds = set(constraint.allowed_activity_kinds)
    eligible_activities = sorted(
        aid for aid, kind in activity_kinds_by_id.items() if kind in allowed_kinds
    )

    # Check if any member atom is still pending/deferred/failed
    for atom_id in constraint.atom_ids:
        res = atom_results_by_id.get(atom_id)
        if res is None or res.verdict is None:
            return SharedActivityVerificationV2(
                constraint_id=constraint.id,
                atom_ids=list(constraint.atom_ids),
                verdict=None,
                reason_code="deferred_by_call_budget",
                witness_activity_ids=[],
                explanation=(
                    "Contrainte d'activité partagée en attente d'évaluation des critères liés."
                    if query_language == "fr"
                    else "Shared-activity constraint pending assessment of linked criteria."
                ),
            )

    if not eligible_activities:
        return SharedActivityVerificationV2(
            constraint_id=constraint.id,
            atom_ids=list(constraint.atom_ids),
            verdict="not_established",
            reason_code="no_shared_activity_witness",
            witness_activity_ids=[],
            explanation=(
                "Aucune activité éligible trouvée pour vérifier la contrainte commune."
                if query_language == "fr"
                else "No eligible activity found to satisfy the shared-activity constraint."
            ),
        )

    satisfied_witnesses: list[str] = []
    uncertain_witnesses: list[str] = []

    for act_id in eligible_activities:
        act_map = per_activity_atom_verdicts.get(act_id, {})
        verdicts = [act_map.get(atom_id, "not_established") for atom_id in constraint.atom_ids]
        joint = eval_and(verdicts)
        if joint == "satisfied":
            satisfied_witnesses.append(act_id)
        elif joint == "uncertain":
            uncertain_witnesses.append(act_id)

    if satisfied_witnesses:
        return SharedActivityVerificationV2(
            constraint_id=constraint.id,
            atom_ids=list(constraint.atom_ids),
            verdict="satisfied",
            reason_code="shared_activity_witness_found",
            witness_activity_ids=satisfied_witnesses,
            explanation=(
                f"Les critères liés sont tous établis sur la même activité ({', '.join(satisfied_witnesses)})."
                if query_language == "fr"
                else f"All linked criteria are established on the same activity ({', '.join(satisfied_witnesses)})."
            ),
        )

    if uncertain_witnesses:
        return SharedActivityVerificationV2(
            constraint_id=constraint.id,
            atom_ids=list(constraint.atom_ids),
            verdict="uncertain",
            reason_code="context_ambiguous",
            witness_activity_ids=uncertain_witnesses,
            explanation=(
                "Les critères liés pourraient coexister sur une même activité mais les preuves restent incertaines."
                if query_language == "fr"
                else "Linked criteria may coexist on one activity, but evidence remains uncertain."
            ),
        )

    return SharedActivityVerificationV2(
        constraint_id=constraint.id,
        atom_ids=list(constraint.atom_ids),
        verdict="not_established",
        reason_code="no_shared_activity_witness",
        witness_activity_ids=[],
        explanation=(
            "Aucune activité unique ne réunit simultanément tous les critères demandés."
            if query_language == "fr"
            else "No single eligible activity establishes all linked criteria together."
        ),
    )


def evaluate_groups_and_status(
    plan: SearchPlanV2,
    atom_results_by_id: dict[str, AtomVerificationResultV2],
    shared_results_by_id: dict[str, SharedActivityVerificationV2],
) -> tuple[
    list[GroupVerificationV2],
    list[GroupVerificationV2],
    CandidateFinalStatus | None,
    bool,
]:
    """Evaluate all required and preference groups and compute candidate final status.

    Returns ``(required_groups, preference_groups, final_status_or_none, assessment_complete)``.
    When mandatory assessment is incomplete and status is undecidable, returns
    ``(req, pref, "incomplete", False)``.
    """

    def _eval_group(group: PlanGroupV2, *, is_preference: bool) -> GroupVerificationV2:
        branch_results: list[BranchVerificationV2] = []
        any_satisfied = False
        all_complete = True
        any_assessed = False
        completed_branch_verdicts: list[AtomVerdict] = []

        for idx, branch in enumerate(group.any_of):
            atom_verdicts: list[AtomVerdict] = []
            branch_has_fail = False
            branch_incomplete = False
            branch_skipped = False

            for aid in branch.all_of:
                res = atom_results_by_id.get(aid)
                if res is None or res.verdict is None:
                    branch_incomplete = True
                    if res is not None and res.decision_method == "skipped_short_circuit":
                        branch_skipped = True
                else:
                    any_assessed = True
                    atom_verdicts.append(res.verdict)
                    if res.verdict == "not_established":
                        branch_has_fail = True

            for sa in _branch_constraints(branch.all_of, plan.shared_activity_constraints):
                sa_res = shared_results_by_id.get(sa.id)
                if sa_res is None or sa_res.verdict is None:
                    branch_incomplete = True
                else:
                    any_assessed = True
                    atom_verdicts.append(sa_res.verdict)
                    if sa_res.verdict == "not_established":
                        branch_has_fail = True

            if branch_has_fail:
                b_verdict: AtomVerdict | None = "not_established"
                b_complete = True
            elif branch_incomplete:
                b_verdict = None
                b_complete = False
                all_complete = False
            else:
                b_verdict = eval_and(atom_verdicts)
                b_complete = True
                if b_verdict == "satisfied":
                    any_satisfied = True

            if b_verdict is not None:
                completed_branch_verdicts.append(b_verdict)
            branch_results.append(
                BranchVerificationV2(
                    branch_index=idx,
                    atom_ids=list(branch.all_of),
                    verdict=b_verdict,
                    complete=b_complete,
                    skipped=branch_skipped and not b_complete,
                )
            )

        if any_satisfied:
            g_verdict: AtomVerdict | None = "satisfied"
            g_complete = True
            g_assessed = True
        elif all_complete and completed_branch_verdicts:
            g_verdict = eval_or(completed_branch_verdicts)
            g_complete = True
            g_assessed = True
        else:
            g_verdict = None
            g_complete = False
            g_assessed = any_assessed

        return GroupVerificationV2(
            group_id=group.id,
            preference=is_preference,
            verdict=g_verdict,
            complete=g_complete,
            assessed=g_assessed,
            branches=branch_results,
        )

    req_groups = [_eval_group(g, is_preference=False) for g in plan.required_groups]
    pref_groups = [_eval_group(g, is_preference=True) for g in plan.preference_groups]

    if all(g.complete and g.verdict is not None for g in req_groups):
        status = derive_final_status_from_groups([g.verdict for g in req_groups if g.verdict is not None])
        return req_groups, pref_groups, status, True

    # Even if one required group was skipped, >=1 satisfied AND >=1 not_established
    # uniquely determines partial_match under the group truth table.
    req_satisfied = any(g.verdict == "satisfied" for g in req_groups)
    req_failed = any(g.verdict == "not_established" for g in req_groups)
    if req_satisfied and req_failed:
        return req_groups, pref_groups, "partial_match", True

    return req_groups, pref_groups, "incomplete", False
