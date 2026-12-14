"""Bounded retry of the read-only Maven dependency-tree preflight on Central HTTP 429."""

import re
import subprocess
import time

# Keep the previously resolved plugin version; avoid remote prefix/version discovery.
COMMAND = ["mvn", "-B", "-ntp",
           "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:tree",
           "-DoutputFile=target/dependency-tree.txt"]
DELAYS = (30, 60)


def central_rate_limited(output):
    # Require the actual transfer error, not a warning or an unrelated test failure.
    for line in output.splitlines():
        if ("[ERROR]" in line
                and ("Could not transfer artifact" in line or "Could not transfer metadata" in line)
                and "https://repo.maven.apache.org/maven2" in line
                and re.search(r"(?:status code:\s*429|Too Many Requests\s*\(429\))", line)):
            return True
    return False


def main(run=subprocess.run, sleep=time.sleep):
    for attempt in range(len(DELAYS) + 1):
        result = run(COMMAND, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                     text=True, encoding="utf-8", errors="replace", check=False)
        print(result.stdout, end="", flush=True)
        if result.returncode == 0:
            return 0
        if attempt == len(DELAYS) or not central_rate_limited(result.stdout):
            return result.returncode if result.returncode > 0 else 128 - result.returncode
        delay = DELAYS[attempt]
        print(f"Maven Central HTTP 429 during dependency-tree preflight; retry in {delay}s "
              f"(attempt {attempt + 2}/{len(DELAYS) + 1}).", flush=True)
        sleep(delay)
    raise AssertionError("unreachable")


if __name__ == "__main__":
    raise SystemExit(main())
