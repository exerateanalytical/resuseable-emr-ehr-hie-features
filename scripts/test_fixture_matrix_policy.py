"""Guard the isolated fixture matrix against unbounded concurrent downloads."""
from pathlib import Path
import re
import unittest

WORKFLOW = Path(__file__).resolve().parents[1] / ".github/workflows/pack-isolation-and-test-suites.yml"
PACKS = {f"healthcore-pack-{name}" for name in (
    "pharmacy", "diagnostics", "pharma-manufacturing", "life-sciences",
    "emr", "ehr", "his", "hie",
)}


def strategy(source):
    match = re.search(r"(?ms)^  verify-8-industry-packs-isolation:\n.*?^    strategy:\n(.*?)^    steps:\n", source)
    if not match:
        raise AssertionError("Fixture matrix strategy not found")
    return match.group(1)


class FixtureMatrixPolicyTest(unittest.TestCase):
    def test_concurrent_jobs_are_bounded(self):
        block = strategy(WORKFLOW.read_text(encoding="utf-8"))
        limits = re.findall(r"(?m)^      max-parallel: (\d+)$", block)
        self.assertEqual(["2"], limits)

    def test_all_eight_packs_remain_and_fail_fast_is_disabled(self):
        block = strategy(WORKFLOW.read_text(encoding="utf-8"))
        self.assertIn("      fail-fast: false\n", block)
        packs = re.findall(r"(?m)^          - (healthcore-pack-[\w-]+)$", block)
        self.assertEqual(8, len(packs))
        self.assertEqual(PACKS, set(packs))


if __name__ == "__main__":
    unittest.main()
