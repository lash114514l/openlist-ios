#!/usr/bin/env python3
"""Static iOS runtime-safety & regression guardrails for OpenListClient.

Runs in <1s in CI before Xcode builds to block known crash classes:
  1. Mutating URLSessionTask.delegate (e.g. `task.delegate = nil`) inside delegate callbacks
     -> throws NSInvalidArgumentException in -[NSURLSessionTask setDelegate:] (SIGABRT).
  2. Calling UIKit UIGraphicsImageRenderer / UIGraphicsBeginImageContext / UIScreen.main
     from background Services/ or Crypt/ modules.
  3. Re-introducing `@Published var isViewingEncryptedContent` on AppLockManager
     -> causes root ContentView/NavigationStack invalidation mid-push.
  4. Using Swift 6 `nonisolated(unsafe)` under SWIFT_VERSION 5.9.
  5. Unconditional `fatalError(` or `preconditionFailure(` in Services/ or Crypt/.
"""

import os
import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
APP_ROOT = REPO_ROOT / "OpenListClient"
TESTS_ROOT = REPO_ROOT / "OpenListClientTests"

violations: list[str] = []


def strip_line_comment(line: str) -> str:
    idx = line.find("//")
    return line[:idx] if idx >= 0 else line


def scan_file(path: Path) -> None:
    rel = path.relative_to(REPO_ROOT).as_posix()
    text = path.read_text(encoding="utf-8")
    lines = text.splitlines()
    is_core_service = rel.startswith("OpenListClient/Services/") or rel.startswith("OpenListClient/Crypt/")

    for lineno, raw_line in enumerate(lines, start=1):
        code = strip_line_comment(raw_line)
        if not code.strip():
            continue

        # Rule 1: Never clear or reassign URLSessionTask.delegate = nil (throws after resume)
        if re.search(r"\b(?:task|dataTask|downloadTask|uploadTask)\s*\.\s*delegate\s*=\s*nil\b", code):
            violations.append(
                f"{rel}:{lineno}: Forbidden `task.delegate = nil` — mutating URLSessionTask.delegate "
                f"after resume throws NSInvalidArgumentException in -[NSURLSessionTask setDelegate:]."
            )

        # Rule 2: No Swift 6-only `nonisolated(unsafe)` under SWIFT_VERSION 5.9
        if re.search(r"\bnonisolated\s*\(\s*unsafe\s*\)", code):
            violations.append(
                f"{rel}:{lineno}: Forbidden `nonisolated(unsafe)` under SWIFT_VERSION 5.9."
            )

        # Rule 3: No `@Published var isViewingEncryptedContent`
        if rel == "OpenListClient/Services/AppLockManager.swift":
            if re.search(r"@Published\s+var\s+isViewingEncryptedContent\b", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden `@Published var isViewingEncryptedContent` — "
                    f"causes root ContentView/NavigationStack invalidation during subdirectory push."
                )

        # Rule 4: No UIKit graphics renderer or UIScreen.main in background Services/Crypt
        if is_core_service:
            if re.search(r"\bUIGraphicsImageRenderer(?:Format)?\b|\bUIGraphicsBeginImageContext", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden UIKit graphics context in background service; "
                    f"use thread-safe CoreGraphics CGContext instead."
                )
            if re.search(r"\bUIScreen\.main\b", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden `UIScreen.main` in Services/Crypt."
                )

            # Rule 5: No fatalError / preconditionFailure in core Services/Crypt
            if re.search(r"\b(?:fatalError|preconditionFailure)\s*\(", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden fatalError/preconditionFailure in Services/Crypt."
                )

    # Rule 6: Check inside `urlSession(_:task:didCompleteWithError:)` for ANY `.delegate =`
    for m in re.finditer(r"func\s+urlSession\s*\([^)]*didCompleteWithError[^)]*\)\s*\{", text):
        start = m.end()
        depth = 1
        pos = start
        while pos < len(text) and depth > 0:
            ch = text[pos]
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
            pos += 1
        body = text[start : pos - 1]
        for bm in re.finditer(r"\.delegate\s*=", body):
            line_num = text[: start + bm.start()].count("\n") + 1
            violations.append(
                f"{rel}:{line_num}: Forbidden `.delegate =` inside `didCompleteWithError` callback."
            )


def main() -> int:
    swift_files = sorted(APP_ROOT.rglob("*.swift"))
    if TESTS_ROOT.exists():
        swift_files.extend(sorted(TESTS_ROOT.rglob("*.swift")))

    if not swift_files:
        print("ERROR: No Swift source files found to scan.", file=sys.stderr)
        return 1

    for sf in swift_files:
        scan_file(sf)

    if violations:
        print(f"FAILED: {len(violations)} static safety guardrail violation(s) found:", file=sys.stderr)
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1

    print(f"PASS: Static iOS safety guardrails checked {len(swift_files)} Swift files with 0 violations.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
