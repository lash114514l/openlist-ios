#!/usr/bin/env python3
"""Static iOS runtime-safety & security regression guardrails for OpenListClient.

Runs in <1s in CI before Xcode builds to block known crash & security regression classes:
  1. Mutating URLSessionTask.delegate (e.g. `task.delegate = nil`) inside delegate callbacks
     -> throws NSInvalidArgumentException in -[NSURLSessionTask setDelegate:] (SIGABRT).
  2. Calling UIKit UIGraphicsImageRenderer / UIGraphicsBeginImageContext / UIScreen.main
     from background Services/ or Crypt/ modules.
  3. Re-introducing `@Published var isViewingEncryptedContent` on AppLockManager
     -> causes root ContentView/NavigationStack invalidation mid-push.
  4. Using Swift 6 `nonisolated(unsafe)` under SWIFT_VERSION 5.9.
  5. Unconditional `fatalError(` or `preconditionFailure(` in Services/ or Crypt/.
  6. Mutating `.delegate =` inside `urlSession(_:task:didCompleteWithError:)`.
  7. Setting `NSAppTransportSecurity.NSAllowsArbitraryLoads = true` in Info.plist.
  8. Using backup-synced `kSecAttrAccessibleAfterFirstUnlock` (without `ThisDeviceOnly`)
     in KeychainStore.swift.
  9. Breaking `blockNetworkRuleJSON` (missing, invalid JSON, or `|` alternation unsupported by
     WebKit Content Blocker DFA) or injecting `Authorization` headers in WebPreviewView.swift.
 10. Dropping `Cache-Control: no-store` or loopback `requiredLocalEndpoint` binding in
     CryptLocalProxyServer.swift.
"""

import argparse
import json
import plistlib
import re
import sys
from pathlib import Path


def strip_swift_comments(text: str) -> str:
    """Replace Swift `//` and nested `/* ... */` comments with spaces while preserving
    newlines and ignoring comment-like sequences inside string literals (`"..."`, `\"\"\"...\"\"\"`)."""
    out: list[str] = []
    n = len(text)
    i = 0
    while i < n:
        ch = text[i]
        # Triple-quoted string literal
        if text.startswith('"""', i):
            out.append('"""')
            i += 3
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    out.append(text[i : i + 2])
                    i += 2
                elif text.startswith('"""', i):
                    out.append('"""')
                    i += 3
                    break
                else:
                    out.append(text[i])
                    i += 1
            continue

        # Single-line string literal
        if ch == '"':
            out.append(ch)
            i += 1
            while i < n:
                c = text[i]
                if c == "\\" and i + 1 < n:
                    out.append(text[i : i + 2])
                    i += 2
                elif c == '"':
                    out.append(c)
                    i += 1
                    break
                elif c == "\n":
                    out.append(c)
                    i += 1
                    break
                else:
                    out.append(c)
                    i += 1
            continue

        # Line comment
        if text.startswith("//", i):
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
            continue

        # Nested block comment
        if text.startswith("/*", i):
            depth = 1
            out.append("  ")
            i += 2
            while i < n and depth > 0:
                if text.startswith("/*", i):
                    depth += 1
                    out.append("  ")
                    i += 2
                elif text.startswith("*/", i):
                    depth -= 1
                    out.append("  ")
                    i += 2
                else:
                    out.append("\n" if text[i] == "\n" else " ")
                    i += 1
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def scan_swift_file(path: Path, repo_root: Path, violations: list[str]) -> None:
    rel = path.relative_to(repo_root).as_posix()
    raw_text = path.read_text(encoding="utf-8")
    code_text = strip_swift_comments(raw_text)
    lines = code_text.splitlines()
    is_core_service = rel.startswith("OpenListClient/Services/") or rel.startswith("OpenListClient/Crypt/")

    for lineno, code in enumerate(lines, start=1):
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
    for m in re.finditer(r"func\s+urlSession\s*\([^)]*didCompleteWithError[^)]*\)\s*\{", code_text):
        start = m.end()
        depth = 1
        pos = start
        while pos < len(code_text) and depth > 0:
            ch = code_text[pos]
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
            pos += 1
        body = code_text[start : pos - 1]
        for bm in re.finditer(r"\.delegate\s*=", body):
            line_num = code_text[: start + bm.start()].count("\n") + 1
            violations.append(
                f"{rel}:{line_num}: Forbidden `.delegate =` inside `didCompleteWithError` callback."
            )


def check_info_plist_ats(app_root: Path, repo_root: Path, violations: list[str]) -> int:
    """Rule 7: Ensure Info.plist does NOT set NSAppTransportSecurity.NSAllowsArbitraryLoads = true."""
    candidates = [
        app_root / "Resources" / "Info.plist",
        app_root / "Info.plist",
    ]
    existing = [p for p in candidates if p.is_file()]
    if not existing:
        violations.append(
            "OpenListClient/Resources/Info.plist: Missing Info.plist for ATS NSAllowsArbitraryLoads check."
        )
        return 0

    for plist_path in existing:
        rel = plist_path.relative_to(repo_root).as_posix()
        try:
            with plist_path.open("rb") as fh:
                data = plistlib.load(fh)
        except Exception as exc:
            violations.append(f"{rel}: Failed to parse Info.plist ({exc}).")
            continue

        if not isinstance(data, dict):
            violations.append(f"{rel}: Info.plist root is not a dictionary.")
            continue

        ats = data.get("NSAppTransportSecurity")
        if isinstance(ats, dict) and ats.get("NSAllowsArbitraryLoads") is True:
            violations.append(
                f"{rel}: Forbidden `NSAppTransportSecurity.NSAllowsArbitraryLoads = true` — "
                f"disables ATS HTTPS protection globally (IOS-CORE-05)."
            )

    return len(existing)


def check_keychain_accessibility(app_root: Path, repo_root: Path, violations: list[str]) -> None:
    """Rule 8: Ensure KeychainStore.swift never uses backup-synced kSecAttrAccessibleAfterFirstUnlock."""
    path = app_root / "Services" / "KeychainStore.swift"
    rel = path.relative_to(repo_root).as_posix()
    if not path.is_file():
        violations.append(f"{rel}: Missing KeychainStore.swift for Keychain accessibility check.")
        return

    code_text = strip_swift_comments(path.read_text(encoding="utf-8"))
    for lineno, code in enumerate(code_text.splitlines(), start=1):
        if re.search(r"\bkSecAttrAccessibleAfterFirstUnlock\b", code):
            violations.append(
                f"{rel}:{lineno}: Forbidden `kSecAttrAccessibleAfterFirstUnlock` without `ThisDeviceOnly` "
                f"— credentials must use `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`."
            )
    if not re.search(r"\bkSecAttrAccessibleAfterFirstUnlockThisDeviceOnly\b", code_text):
        violations.append(
            f"{rel}: Missing `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` accessibility constant."
        )


def check_web_preview_hardening(app_root: Path, repo_root: Path, violations: list[str]) -> None:
    """Rule 9: Ensure WebPreviewView.swift defines valid DFA blockNetworkRuleJSON (no `|`)
    and performs zero `Authorization` header injection."""
    path = app_root / "Views" / "WebPreviewView.swift"
    rel = path.relative_to(repo_root).as_posix()
    if not path.is_file():
        violations.append(f"{rel}: Missing WebPreviewView.swift for sandboxed web preview checks.")
        return

    code_text = strip_swift_comments(path.read_text(encoding="utf-8"))

    # 9a. Extract blockNetworkRuleJSON triple-quoted (or single-line) Swift string literal
    triple_match = re.search(
        r'\bblockNetworkRuleJSON\b[^=]*=\s*"""\s*\n(.*?)\n[ \t]*"""',
        code_text,
        flags=re.DOTALL,
    )
    single_match = None
    if not triple_match:
        single_match = re.search(
            r'\bblockNetworkRuleJSON\b[^=]*=\s*"((?:\\.|[^"\\])*)"',
            code_text,
        )

    if not triple_match and not single_match:
        violations.append(
            f"{rel}: Missing `blockNetworkRuleJSON` WebKit content-blocker rule list (IOS-UI-02)."
        )
    else:
        if triple_match:
            json_payload = triple_match.group(1)
            line_num = code_text[: triple_match.start()].count("\n") + 1
        else:
            assert single_match is not None
            json_payload = bytes(single_match.group(1), "utf-8").decode("unicode_escape")
            line_num = code_text[: single_match.start()].count("\n") + 1

        try:
            rules = json.loads(json_payload)
        except json.JSONDecodeError as exc:
            violations.append(
                f"{rel}:{line_num}: `blockNetworkRuleJSON` is not valid JSON ({exc})."
            )
            rules = None

        if rules is not None:
            if not isinstance(rules, list) or len(rules) == 0:
                violations.append(
                    f"{rel}:{line_num}: `blockNetworkRuleJSON` must be a non-empty JSON array of rules."
                )
            else:
                for idx, rule in enumerate(rules):
                    if not isinstance(rule, dict):
                        violations.append(
                            f"{rel}:{line_num}: `blockNetworkRuleJSON` rule[{idx}] must be a JSON object."
                        )
                        continue
                    trigger = rule.get("trigger")
                    url_filter = trigger.get("url-filter") if isinstance(trigger, dict) else None
                    if not isinstance(url_filter, str) or not url_filter:
                        violations.append(
                            f"{rel}:{line_num}: `blockNetworkRuleJSON` rule[{idx}] missing string `trigger.url-filter`."
                        )
                    elif "|" in url_filter:
                        violations.append(
                            f"{rel}:{line_num}: `blockNetworkRuleJSON` rule[{idx}] `url-filter` contains `|` "
                            f"alternation ({url_filter!r}), which WebKit Content Blocker DFA rejects."
                        )

    # 9b. Ensure no `Authorization` header injection exists in WebPreviewView.swift
    for lineno, code in enumerate(code_text.splitlines(), start=1):
        if re.search(r'"authorization"', code, flags=re.IGNORECASE):
            violations.append(
                f"{rel}:{lineno}: Forbidden `Authorization` header reference/injection in WebPreviewView.swift."
            )


def check_crypt_local_proxy_hardening(app_root: Path, repo_root: Path, violations: list[str]) -> None:
    """Rule 10: Ensure CryptLocalProxyServer.swift sends `Cache-Control: no-store` and binds
    `requiredLocalEndpoint` strictly to loopback."""
    path = app_root / "Services" / "CryptLocalProxyServer.swift"
    rel = path.relative_to(repo_root).as_posix()
    if not path.is_file():
        violations.append(f"{rel}: Missing CryptLocalProxyServer.swift for loopback proxy checks.")
        return

    code_text = strip_swift_comments(path.read_text(encoding="utf-8"))

    if not re.search(r"cache-control:\s*no-store", code_text, flags=re.IGNORECASE):
        violations.append(
            f"{rel}: Missing `Cache-Control: no-store` response header in CryptLocalProxyServer.swift (IOS-CORE-23)."
        )

    if not re.search(r"\brequiredLocalEndpoint\s*=\s*[^;\n]*(?:\.loopback|127\.0\.0\.1)", code_text):
        violations.append(
            f"{rel}: Missing loopback `requiredLocalEndpoint` binding (e.g. `.ipv4(.loopback)`) "
            f"in CryptLocalProxyServer.swift (IOS-CORE-23)."
        )


def run_checks(repo_root: Path) -> tuple[int, list[str], int]:
    app_root = repo_root / "OpenListClient"
    tests_root = repo_root / "OpenListClientTests"
    violations: list[str] = []

    swift_files = sorted(app_root.rglob("*.swift")) if app_root.exists() else []
    if tests_root.exists():
        swift_files.extend(sorted(tests_root.rglob("*.swift")))

    if not swift_files:
        violations.append("ERROR: No Swift source files found to scan.")
        return 1, violations, 0

    for sf in swift_files:
        scan_swift_file(sf, repo_root, violations)

    check_info_plist_ats(app_root, repo_root, violations)
    check_keychain_accessibility(app_root, repo_root, violations)
    check_web_preview_hardening(app_root, repo_root, violations)
    check_crypt_local_proxy_hardening(app_root, repo_root, violations)

    return (1 if violations else 0), violations, len(swift_files)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Static iOS safety & security guardrails for OpenListClient.")
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Path to the OpenList iOS repository root.",
    )
    args = parser.parse_args(argv)

    repo_root = args.repo_root.resolve()
    exit_code, violations, scanned_count = run_checks(repo_root)

    if violations:
        print(f"FAILED: {len(violations)} static safety guardrail violation(s) found:", file=sys.stderr)
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return exit_code

    print(
        f"PASS: Static iOS safety guardrails checked {scanned_count} Swift files "
        f"+ Info.plist ATS + Keychain + WebPreview + CryptLocalProxy with 0 violations."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
