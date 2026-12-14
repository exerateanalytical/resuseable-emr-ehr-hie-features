"""Retry only the observed Maven install-plugin resolution failure in fixture setup."""

import argparse
import subprocess
import time

from maven_dependency_tree_retry import DELAYS, central_rate_limited

PACKS = tuple(f"healthcore-pack-{name}" for name in (
    "pharmacy", "diagnostics", "pharma-manufacturing", "life-sciences",
    "emr", "ehr", "his", "hie",
))
PLUGIN = "org.apache.maven.plugins:maven-install-plugin"


def command(pack):
    if pack not in PACKS:
        raise ValueError("Unknown fixture pack")
    return ["mvn", "-B", "-ntp", "install", "-DskipTests", "-pl",
            f"healthcore-bom,packs/{pack},healthcore-testing", "-am"]


def retryable(output):
    errors = [line for line in output.splitlines() if "[ERROR]" in line]
    if any("Failed to execute goal" in line or "COMPILATION ERROR" in line
           or "There are test failures" in line for line in errors):
        return False
    return (any(f"Plugin {PLUGIN}:" in line and "could not be resolved" in line
                for line in errors)
            and any(f"Could not transfer artifact {PLUGIN}:pom:" in line
                    and central_rate_limited(line) for line in errors))


def main(pack, run=subprocess.run, sleep=time.sleep):
    args = command(pack)
    for attempt in range(len(DELAYS) + 1):
        result = run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                     text=True, encoding="utf-8", errors="replace", check=False)
        print(result.stdout, end="", flush=True)
        if result.returncode == 0:
            return 0
        if result.returncode < 0:
            return 128 - result.returncode
        if attempt == len(DELAYS) or not retryable(result.stdout):
            return result.returncode
        delay = DELAYS[attempt]
        print(f"Maven Central install-plugin HTTP 429; retry fixture setup in {delay}s.", flush=True)
        sleep(delay)
    raise AssertionError("unreachable")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", choices=PACKS)
    raise SystemExit(main(parser.parse_args().pack))
