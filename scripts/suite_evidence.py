"""Classify Surefire counts without crediting skipped tests as executed."""

from xml.etree import ElementTree as ET


def suite_status(tests, failures, errors, skipped):
    if min(tests, failures, errors, skipped) < 0 or failures + errors + skipped > tests:
        return "INVALID COUNTS"
    if failures or errors:
        return "FAIL"
    if tests == 0:
        return "NO TEST EVIDENCE"
    if skipped == tests:
        return "SKIPPED"
    if skipped:
        return "PARTIAL (SKIPPED)"
    return "PASS"


def parse_surefire(mod_dir):
    """Validate each report before aggregation; never default missing counts to zero."""
    totals = [0, 0, 0, 0]
    for path in sorted(mod_dir.glob("TEST-*.xml")):
        try:
            root = ET.parse(path).getroot()
            if root.tag != "testsuite":
                raise ValueError("expected testsuite root")
            counts = [int(root.attrib[key]) for key in ("tests", "failures", "errors", "skipped")]
            if suite_status(*counts) == "INVALID COUNTS":
                raise ValueError("inconsistent suite counts")
        except (ET.ParseError, OSError, KeyError, ValueError):
            raise ValueError(f"Invalid Surefire evidence: {path}") from None
        totals = [left + right for left, right in zip(totals, counts)]
    return tuple(totals)
