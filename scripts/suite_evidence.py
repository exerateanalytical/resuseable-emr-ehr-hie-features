"""Classify Surefire counts without crediting skipped tests as executed."""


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
