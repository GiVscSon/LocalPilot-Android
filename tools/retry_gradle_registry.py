#!/usr/bin/env python3
"""Retry ONLY transient HTTP Maven/Gradle registry errors, never failed tests.

The command is invoked as an argv array without a shell. Output is shown in
real time, while only a bounded tail is retained for checking HTTP 429/5xx.
No build failure can become PASS without a subsequent actual exit code 0.
"""
from __future__ import annotations

import argparse
from collections import deque
import re
import subprocess
import sys
import time

RETRIABLE = re.compile(
    r"(?:Received\s+status\s+code|HTTP(?:/1(?:\.[01])?)?|response\s+code)"
    r"\s*[:=]?\s*(429|5[0-9][0-9])\b", re.IGNORECASE
)
REGISTRIES = ("repo.maven.apache.org", "plugins.gradle.org",
              "dl.google.com", "maven.google.com")


def should_retry(output: str) -> bool:
    """Only a failed attempt with an actual source registry HTTP status qualifies."""
    return any(domain in output for domain in REGISTRIES) and bool(RETRIABLE.search(output))


def run(command: list[str], backoffs: list[int]) -> int:
    if not command or command[0].startswith("-"):
        raise ValueError("Expected executable after --")
    for attempt in range(len(backoffs) + 1):
        print(f"GRADLE_ATTEMPT {attempt + 1}/{len(backoffs) + 1}",
              flush=True)
        try:
            process = subprocess.Popen(command, stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True,
                                       encoding="utf-8", errors="replace")
        except OSError as error:
            print("GRADLE_EXEC_ERROR: " + type(error).__name__,
                  file=sys.stderr, flush=True)
            return 127
        tail = deque(maxlen=2500)
        assert process.stdout is not None
        for line in process.stdout:
            print(line, end="", flush=True)
            tail.append(line[-2000:])
        code = process.wait()
        if code == 0:
            print("GRADLE_ACTUAL_SUCCESS", flush=True)
            return 0
        retriable = should_retry("".join(tail))
        if not retriable or attempt == len(backoffs):
            print("GRADLE_STOP code=" + str(code) + " transient_http=" +
                  str(retriable) + " attempts=" + str(attempt + 1),
                  file=sys.stderr, flush=True)
            return code
        delay = backoffs[attempt]
        print("GRADLE_RETRY_TRANSIENT_HTTP code=" + str(code) +
              " backoff_seconds=" + str(delay), flush=True)
        time.sleep(delay)
    raise AssertionError("unreachable")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--backoff", default="60,180",
                   help="Comma-separated bounded delays before the next attempt")
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    raw = a.command[1:] if a.command and a.command[0] == "--" else a.command
    try:
        backoffs = [int(x) for x in a.backoff.split(",")]
        if not 0 <= len(backoffs) <= 4 or any(not 0 <= x <= 600 for x in backoffs):
            raise ValueError("Unsupported retry schedule")
        return run(raw, backoffs)
    except ValueError as error:
        p.error(str(error))


if __name__ == "__main__":
    sys.exit(main())
