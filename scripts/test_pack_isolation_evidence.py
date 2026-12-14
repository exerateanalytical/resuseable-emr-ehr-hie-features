import unittest

from pack_isolation_evidence import PACKS, pack_evidence


class PackIsolationEvidenceTest(unittest.TestCase):
    def test_full_matrix_success(self):
        self.assertIn("All 8 configured packs verified", pack_evidence("success", "success", ""))
        self.assertEqual(8, len(PACKS))

    def test_failed_cancelled_skipped_and_unknown_matrix(self):
        for result in ("failure", "cancelled", "skipped", "unknown", ""):
            with self.subTest(result=result):
                evidence = pack_evidence("success", result, "")
                self.assertIn("not established", evidence)
                self.assertNotIn("All 8", evidence)

    def test_failed_or_missing_suite(self):
        for result in ("failure", "cancelled", "skipped", "unknown", ""):
            with self.subTest(result=result):
                self.assertIn("not established", pack_evidence(result, "success", ""))

    def test_each_selected_pack_only(self):
        for pack in PACKS:
            with self.subTest(pack=pack):
                evidence = pack_evidence("success", "success", pack)
                self.assertIn(f"Selected pack `{pack}` verified", evidence)
                self.assertIn("other seven not verified", evidence)
                self.assertNotIn("All 8", evidence)

    def test_selected_pack_failure(self):
        evidence = pack_evidence("success", "failure", "healthcore-pack-hie")
        self.assertIn("not established", evidence)
        self.assertNotIn("Selected pack", evidence)

    def test_invalid_selection_not_echoed_or_credited(self):
        for selection in ("unknown", " ", "healthcore-pack-hie\n", "| fabricated result |"):
            with self.subTest(selection=selection):
                self.assertEqual("Invalid pack selection; no verification credited.",
                                 pack_evidence("success", "success", selection))


if __name__ == "__main__":
    unittest.main()
