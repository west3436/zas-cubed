#!/usr/bin/env python3
"""Download what every row of the Adapter tests workflow needs (COMPAT-004).

Runs prepareAdapterRun, which gets a run ready without starting its
server, for each row of .github/workflows/compat-adapters.yml. The workflow's
first job does this on main and saves the Gradle user home, which the rows then
restore, so they don't all ask Maven Central for the same files at once.

Rows of different adapters share one Gradle call, since each adapter has
properties of its own. -Pcontent=off is left out: it changes what a run
switches on, not what it needs.

Usage: python scripts/adapter_dependencies.py
Needs only Python 3 and its standard library.
"""

import itertools
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "compat-adapters.yml"
ROW = re.compile(r"^ +- adapter: .*\n +task: \"(:[\w-]+):runAdapterGameTestServer([^\"]*)\"$", re.MULTILINE)


def rounds():
    """Return the Gradle arguments of each call: at most one row of each adapter."""
    text = WORKFLOW.read_text(encoding="utf-8")
    rows = ROW.findall(text)
    if not rows or len(rows) != len(re.findall(r"^ +- adapter: ", text, re.MULTILINE)):
        sys.exit(f"A row of {WORKFLOW.name} doesn't run an adapter's runAdapterGameTestServer, so this can't prepare it.")
    adapters = {}
    for project, properties in rows:
        call = [f"{project}:prepareAdapterRun", *properties.replace("-Pcontent=off", "").split()]
        calls = adapters.setdefault(project, [])
        if call not in calls:
            calls.append(call)
    for calls in itertools.zip_longest(*adapters.values(), fillvalue=[]):
        yield list(itertools.chain.from_iterable(calls))


def main():
    gradlew = str(ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew"))
    failed = 0
    for arguments in rounds():
        print("./gradlew", *arguments, flush=True)
        # One adapter that doesn't compile must not keep the others' files out of the cache.
        failed += subprocess.run([gradlew, "--continue", *arguments], cwd=ROOT).returncode != 0
    if failed:
        sys.exit(f"{failed} of the Gradle calls failed.")


if __name__ == "__main__":
    main()
