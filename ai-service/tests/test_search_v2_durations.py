"""Unit tests for STEP 05 deterministic FR/EN duration parsing and conflict checks."""

from __future__ import annotations

import unittest

from app.search.planning.durations import (
    find_query_duration_mentions,
    has_conflicting_duration_bounds,
    has_no_experience_required_phrase,
    has_strict_gt_wording,
    parse_duration_phrase,
)


class DurationParsingTests(unittest.TestCase):
    def test_standard_fr_and_en_duration_expressions(self) -> None:
        cases = [
            ("au moins 2 ans", 24, "gte"),
            ("au moins deux ans", 24, "gte"),
            ("At least 18 months", 18, "gte"),
            ("Au moins 1 an et 6 mois", 18, "gte"),
            ("At least two years", 24, "gte"),
            ("At least 1.5 years", 18, "gte"),
            ("Au moins 1,5 an", 18, "gte"),
            ("Au moins 6 mois", 6, "gte"),
            ("Expérience salariée de 3 ans", 36, "gte"),
            ("More than two years", 24, "gt"),
            ("plus de 2 ans", 24, "gt"),
            ("maximum 12 mois", 12, "lte"),
            ("moins de 6 mois", 6, "lt"),
            ("un an et demi", 18, "gte"),
            ("one year and six months", 18, "gte"),
        ]
        for text, expected_months, expected_comp in cases:
            with self.subTest(text=text):
                parsed = parse_duration_phrase(text)
                self.assertIsNotNone(parsed)
                assert parsed is not None
                self.assertTrue(parsed.exact)
                self.assertEqual(parsed.months, expected_months)
                self.assertEqual(parsed.comparison, expected_comp)

    def test_non_integer_fractional_months_are_not_silently_rounded(self) -> None:
        for text in ("1.3 years", "1,7 an", "0.25 ans"):
            # 0.25 * 12 = 3 (exact!), whereas 1.3 * 12 = 15.6 and 1.7 * 12 = 20.4 are fractional.
            parsed = parse_duration_phrase(text)
            self.assertIsNotNone(parsed)
            assert parsed is not None
            if text == "0.25 ans":
                self.assertTrue(parsed.exact)
                self.assertEqual(parsed.months, 3)
            else:
                self.assertFalse(parsed.exact)
                self.assertIsNone(parsed.months)
                self.assertEqual(parsed.issue_code, "fractional_months_unsupported")

    def test_versions_and_cefr_levels_never_trigger_duration_detection(self) -> None:
        queries = [
            "Compétences en Java 21 et .NET 8, anglais B2 minimum.",
            "Python 3.13, C1 English, Angular 17",
            "HTML5, CSS3, OAuth2, B2",
            "Développeur senior en Python.",
        ]
        for query in queries:
            with self.subTest(query=query):
                self.assertEqual(find_query_duration_mentions(query), [])
                self.assertIsNone(parse_duration_phrase(query))

    def test_strict_comparator_and_no_experience_required_helpers(self) -> None:
        self.assertTrue(has_strict_gt_wording("More than two years of salaried Java experience."))
        self.assertTrue(has_strict_gt_wording("plus de 3 ans"))
        self.assertFalse(has_strict_gt_wording("au moins 2 ans"))
        self.assertTrue(has_no_experience_required_phrase("Compétences en Docker, sans expérience obligatoire."))
        self.assertTrue(has_no_experience_required_phrase("Docker skills, no experience required."))
        self.assertFalse(has_no_experience_required_phrase("Développeur Python sans Django."))

    def test_conflicting_duration_bounds(self) -> None:
        self.assertTrue(has_conflicting_duration_bounds([("gte", 36), ("lte", 12)]))
        self.assertTrue(has_conflicting_duration_bounds([("gt", 24), ("lte", 24)]))
        self.assertTrue(has_conflicting_duration_bounds([("gte", 24), ("lt", 24)]))
        self.assertFalse(has_conflicting_duration_bounds([("gte", 12), ("lte", 36)]))
        self.assertFalse(has_conflicting_duration_bounds([("gt", 24), ("lte", 36)]))


if __name__ == "__main__":
    unittest.main()
