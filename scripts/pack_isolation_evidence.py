"""Conservative pack-isolation evidence from GitHub Actions job results."""

PACKS = frozenset({
    "healthcore-pack-pharmacy",
    "healthcore-pack-diagnostics",
    "healthcore-pack-pharma-manufacturing",
    "healthcore-pack-life-sciences",
    "healthcore-pack-emr",
    "healthcore-pack-ehr",
    "healthcore-pack-his",
    "healthcore-pack-hie",
})


def pack_evidence(suite_status: str, pack_status: str, pack_filter: str) -> str:
    if pack_filter and pack_filter not in PACKS:
        return "Invalid pack selection; no verification credited."
    if suite_status != "success" or pack_status != "success":
        return "Full verification not established; inspect individual job and step conclusions."
    if pack_filter:
        return f"Selected pack `{pack_filter}` verified; other seven not verified in this run."
    return "All 8 configured packs verified with `HealthCoreDataFixture` in this run."
