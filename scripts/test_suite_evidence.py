import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from suite_evidence import parse_surefire, suite_status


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


class SurefireIngestionTest(unittest.TestCase):
    def test_missing_directory_and_empty_directory_have_no_evidence(self):
        with TemporaryDirectory() as tmp:
            self.assertEqual(parse_surefire(Path(tmp)), (0, 0, 0, 0))
            self.assertEqual(parse_surefire(Path(tmp) / "missing"), (0, 0, 0, 0))

    def test_valid_reports_preserve_all_counts(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "TEST-a.xml").write_text('<testsuite tests="4" failures="1" errors="0" skipped="1"/>')
            (folder / "TEST-b.xml").write_text('<testsuite tests="3" failures="0" errors="1" skipped="0"/>')
            self.assertEqual(parse_surefire(folder), (7, 1, 1, 1))

    def test_missing_or_non_numeric_attributes_rejected(self):
        for xml in ['<testsuite tests="4" failures="0" errors="0"/>',
                    '<testsuite tests="4" failures="bad" errors="0" skipped="0"/>']:
            with self.subTest(xml=xml), TemporaryDirectory() as tmp:
                folder = Path(tmp)
                (folder / "TEST-a.xml").write_text(xml)
                with self.assertRaisesRegex(ValueError, "Invalid Surefire evidence"):
                    parse_surefire(folder)

    def test_invalid_individual_counts_cannot_be_masked_by_other_reports(self):
        for xml in ['<testsuite tests="2" failures="0" errors="0" skipped="3"/>',
                    '<testsuite tests="2" failures="-1" errors="0" skipped="0"/>']:
            with self.subTest(xml=xml), TemporaryDirectory() as tmp:
                folder = Path(tmp)
                (folder / "TEST-a.xml").write_text(xml)
                (folder / "TEST-b.xml").write_text('<testsuite tests="10" failures="0" errors="0" skipped="0"/>')
                with self.assertRaisesRegex(ValueError, "Invalid Surefire evidence"):
                    parse_surefire(folder)

    def test_malformed_xml_and_wrong_root_rejected(self):
        for xml in ['<testsuite', '<other tests="4" failures="0" errors="0" skipped="0"/>']:
            with self.subTest(xml=xml), TemporaryDirectory() as tmp:
                folder = Path(tmp)
                (folder / "TEST-a.xml").write_text(xml)
                with self.assertRaisesRegex(ValueError, "Invalid Surefire evidence"):
                    parse_surefire(folder)


if __name__ == "__main__":
    unittest.main()
