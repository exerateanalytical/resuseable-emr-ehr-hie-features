import unittest

from suite_evidence import suite_status


class SuiteEvidenceTest(unittest.TestCase):
    def test_complete_pass(self):
        self.assertEqual(suite_status(4, 0, 0, 0), "PASS")

    def test_no_test_evidence(self):
        self.assertEqual(suite_status(0, 0, 0, 0), "NO TEST EVIDENCE")

    def test_all_skipped(self):
        self.assertEqual(suite_status(4, 0, 0, 4), "SKIPPED")

    def test_partially_skipped(self):
        self.assertEqual(suite_status(4, 0, 0, 1), "PARTIAL (SKIPPED)")

    def test_failure_or_error_takes_precedence(self):
        for counts in [(4, 1, 0, 2), (4, 0, 1, 2)]:
            self.assertEqual(suite_status(*counts), "FAIL")

    def test_impossible_counts(self):
        for counts in [(4, 0, 0, 5), (4, 3, 2, 0), (4, 0, 0, -1)]:
            self.assertEqual(suite_status(*counts), "INVALID COUNTS")


if __name__ == "__main__":
    unittest.main()
