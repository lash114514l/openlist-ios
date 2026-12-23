#!/usr/bin/env python3
"""Static Android runtime-safety & regression guardrails for OpenListAndroid.

Runs in <1s in CI before Gradle builds to block known crash & leak classes:
  1. Unclosed OkHttp responses in `data/network/` & `core/ucdp/` (naked `.execute()`
     without `.use { ... }` or `try/finally` close -> connection pool leaks / OOM).
  2. Blocking the main/UI thread with `runBlocking` inside `ui/` composables or `MainActivity.kt`.
  3. Re-introducing reactive `MutableStateFlow` / `mutableStateOf` on
     `isViewingEncryptedContent` in `AppLockManager.kt` (must stay a non-reactive
     computed property over a Set of active viewer IDs).
  4. Leaking Android UI classes (`android.app.Activity`, `android.view.Window`,
     `android.view.View`, `Resources.getSystem()`) into pure `core/crypt/` or `core/ucdp/`.
  5. Unconditional crash traps (`TODO(`, `error(`, `AssertionError(`) inside
     `core/crypt/` or `core/ucdp/`.
  6. Hardcoded tokens/secrets or forbidden `Bearer ` prefix on OpenList `Authorization`
     headers (OpenList API expects the raw token without `Bearer `).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
APP_JAVA_ROOT = REPO_ROOT / "app" / "src" / "main" / "java"

violations: list[str] = []


def strip_kotlin_comments(text: str) -> list[str]:
    """Strip /* ... */ and // comments while preserving exact 1-based line numbers."""
    out: list[str] = []
    i = 0
    n = len(text)
    in_block = False
    in_string = False
    in_triple = False
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_block:
            if ch == "*" and nxt == "/":
                in_block = False
                out.append("  ")
                i += 2
            elif ch == "\n":
                out.append("\n")
                i += 1
            else:
                out.append(" ")
                i += 1
        elif in_triple:
            if text[i : i + 3] == '"""':
                in_triple = False
                out.append('"""')
                i += 3
            else:
                out.append(ch)
                i += 1
        elif in_string:
            out.append(ch)
            if ch == "\\" and i + 1 < n:
                out.append(nxt)
                i += 2
            elif ch == '"':
                in_string = False
                i += 1
            else:
                i += 1
        else:
            if text[i : i + 3] == '"""':
                in_triple = True
                out.append('"""')
                i += 3
            elif ch == '"':
                in_string = True
                out.append(ch)
                i += 1
            elif ch == "/" and nxt == "*":
                in_block = True
                out.append("  ")
                i += 2
            elif ch == "/" and nxt == "/":
                while i < n and text[i] != "\n":
                    out.append(" ")
                    i += 1
            else:
                out.append(ch)
                i += 1
    return "".join(out).splitlines()


def _has_safe_execute_close(lines: list[str], idx: int) -> bool:
    """Return True if `.execute()` at 0-based `idx` is closed via `.use` or `try/finally`."""
    line = lines[idx]
    next_line = lines[idx + 1] if idx + 1 < len(lines) else ""
    combined_local = f"{line} {next_line}"

    # Direct chaining: call.execute().use { ... }
    if re.search(r"\.execute\s*\(\s*\)\s*\.\s*use\b", combined_local):
        return True

    # Variable assignment followed by `.use` or `try { ... } finally { ...close() }`
    assign = re.search(r"\b(?:val|var)\s+(\w+)\s*=\s*.*\.execute\s*\(\s*\)", line)
    window = "\n".join(lines[idx : min(len(lines), idx + 60)])
    if assign:
        var_name = re.escape(assign.group(1))
        if re.search(rf"\b{var_name}\s*\.\s*use\b", window):
            return True
        if re.search(r"\bfinally\s*\{", window) and re.search(
            rf"\b{var_name}\s*(?:\?\.|\.)\s*close\s*\(", window
        ):
            return True

    # Fallback: response closed in a nearby finally block (e.g., `response?.close()`)
    if re.search(r"\bfinally\s*\{", window) and re.search(r"(?:\?\.|\.)close\s*\(", window):
        return True

    return False


def scan_file(path: Path) -> None:
    rel = path.relative_to(REPO_ROOT).as_posix()
    text = path.read_text(encoding="utf-8")
    lines = strip_kotlin_comments(text)

    is_network_or_ucdp = "/data/network/" in rel or "/core/ucdp/" in rel
    is_crypt_or_ucdp = "/core/crypt/" in rel or "/core/ucdp/" in rel
    is_ui_or_main = "/ui/" in rel or path.name == "MainActivity.kt"
    is_app_lock_manager = path.name == "AppLockManager.kt"

    for idx, code in enumerate(lines):
        lineno = idx + 1
        stripped = code.strip()
        if not stripped:
            continue

        # Rule 1: OkHttp `.execute()` in data/network/ & core/ucdp/ must close responses safely
        if is_network_or_ucdp and re.search(r"\.execute\s*\(\s*\)", code):
            if not _has_safe_execute_close(lines, idx):
                violations.append(
                    f"{rel}:{lineno}: Naked OkHttp `.execute()` without `.use {{ ... }}` or "
                    f"`try/finally` `.close()` in network/UCDP layer."
                )

        # Rule 2: No `runBlocking` in UI composables or MainActivity
        if is_ui_or_main and re.search(r"\brunBlocking\b", code):
            violations.append(
                f"{rel}:{lineno}: Forbidden `runBlocking` in UI composable or MainActivity "
                f"(risk of ANR / main-thread stall)."
            )

        # Rule 3: No MutableStateFlow / mutableStateOf on `isViewingEncryptedContent` in AppLockManager.kt
        if is_app_lock_manager:
            next_code = lines[idx + 1] if idx + 1 < len(lines) else ""
            pair = f"{code} {next_code}"
            if re.search(
                r"\b_?isViewingEncryptedContent\b[^;\n]*(?:MutableStateFlow|mutableStateOf)\b",
                pair,
            ):
                violations.append(
                    f"{rel}:{lineno}: Forbidden reactive `MutableStateFlow`/`mutableStateOf` on "
                    f"`isViewingEncryptedContent` — must remain a non-reactive computed property "
                    f"over an active-viewer Set."
                )

        # Rule 4: No Android UI classes or Resources.getSystem() in core/crypt/ or core/ucdp/
        if is_crypt_or_ucdp:
            if re.search(
                r"\bandroid\.app\.Activity\b|\bandroid\.view\.Window\b|\bandroid\.view\.View\b|\bResources\.getSystem\s*\(",
                code,
            ):
                violations.append(
                    f"{rel}:{lineno}: Forbidden Android UI/Window/Resources reference inside "
                    f"`core/crypt/` or `core/ucdp/`."
                )

            # Rule 5: No unconditional TODO(, error(, AssertionError( in core/crypt/ or core/ucdp/
            if re.search(r"\bTODO\s*\(|(?<![.\w])error\s*\(|\bAssertionError\s*\(", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden unconditional `TODO(`/ `error(`/ `AssertionError(` "
                    f"inside `core/crypt/` or `core/ucdp/`."
                )

        # Rule 6: No `Bearer ` prefix on OpenList Authorization headers or hardcoded tokens/secrets
        if re.search(r'"Bearer\s', code):
            violations.append(
                f"{rel}:{lineno}: Forbidden `Bearer ` prefix — OpenList `Authorization` header "
                f"must send the raw token without `Bearer `."
            )
        if re.search(
            r'"(?:alist|openlist)-[A-Za-z0-9_-]{16,}"|"eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}"|"ghp_[A-Za-z0-9]{20,}"',
            code,
        ):
            violations.append(
                f"{rel}:{lineno}: Possible hardcoded API token or secret literal detected."
            )


def main() -> int:
    if not APP_JAVA_ROOT.exists():
        print(f"ERROR: Kotlin source root not found: {APP_JAVA_ROOT}", file=sys.stderr)
        return 1

    kt_files = sorted(APP_JAVA_ROOT.rglob("*.kt"))
    if not kt_files:
        print(f"ERROR: No Kotlin source files found under {APP_JAVA_ROOT}.", file=sys.stderr)
        return 1

    for kt_file in kt_files:
        scan_file(kt_file)

    if violations:
        print(
            f"FAILED: {len(violations)} static Android safety guardrail violation(s) found:",
            file=sys.stderr,
        )
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1

    print(
        f"PASS: Static Android safety guardrails checked {len(kt_files)} Kotlin files with 0 violations."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
