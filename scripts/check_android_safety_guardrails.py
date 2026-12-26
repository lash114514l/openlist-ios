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
  7. Re-introducing `android:usesCleartextTraffic="true"` in `AndroidManifest.xml` (AND-CORE-08).
  8. Broad `FileProvider` root exposure (`path="."`, `./`, `/`, `""`, `<root-path>`, or
     exposing `datastore` / `openlist_crypt_tmp`) in `res/xml/file_paths.xml` (AND-CORE-04).
  9. Trusting user-installed CAs (`<certificates src="user"`) or enabling cleartext traffic
     inside `<base-config>` of `res/xml/network_security_config.xml` (AND-CORE-08).
  10. Re-introducing `Authorization` header injection or `fetchSameOriginSubresource` in
     `WebPreviewScreen.kt` (AND-UI-02).
  11. Enabling libmpv disk caching (`"cache-on-disk"` paired with `"yes"` or `cache-on-disk=yes`)
     anywhere in Android source sets (must always remain `"no"` to prevent plaintext media spills).
  12. Missing explicit `"cache-on-disk"` -> `"no"` setting in `MpvConfigBuilder.kt`.
  13. Enabling `multiple_requests=1` in libmpv/lavf stream options (incompatible with
     `CryptLocalProxyServer` `Connection: close` + FIN semantics).
  14. Importing or referencing `dev.jdtech.mpv.MPVLib` inside `ui/` or `MainActivity.kt`
     (JNI surface must remain strictly isolated under `player/engine/`).
"""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
APP_SRC_ROOT = REPO_ROOT / "app" / "src"
APP_MAIN_ROOT = APP_SRC_ROOT / "main"
APP_JAVA_ROOT = APP_MAIN_ROOT / "java"
APP_JAVA_ROOTS = (
    APP_MAIN_ROOT / "java",
    APP_SRC_ROOT / "mpvEnabled" / "java",
    APP_SRC_ROOT / "mpvDisabled" / "java",
)
ANDROID_MANIFEST_PATH = APP_MAIN_ROOT / "AndroidManifest.xml"
FILE_PATHS_XML_PATH = APP_MAIN_ROOT / "res" / "xml" / "file_paths.xml"
NETWORK_SECURITY_CONFIG_PATH = APP_MAIN_ROOT / "res" / "xml" / "network_security_config.xml"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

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
    is_web_preview = path.name == "WebPreviewScreen.kt"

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

        # Rule 10: No Authorization header injection or fetchSameOriginSubresource in WebPreviewScreen.kt
        if is_web_preview:
            if re.search(r"\bfetchSameOriginSubresource\b", code):
                violations.append(
                    f"{rel}:{lineno}: Forbidden `fetchSameOriginSubresource` in `WebPreviewScreen.kt` "
                    f"(untrusted HTML/SVG previews must remain sandboxed without credentialed subresource proxy)."
                )
            if re.search(r'"authorization"', code, flags=re.IGNORECASE):
                violations.append(
                    f"{rel}:{lineno}: Forbidden `Authorization` header reference in `WebPreviewScreen.kt` "
                    f"(never attach OpenList credentials to WebView requests)."
                )

        # Rule 11: Forbid libmpv `"cache-on-disk"` paired with `"yes"` anywhere in app/src/
        if re.search(r"cache-on-disk", code, flags=re.IGNORECASE):
            window_3 = " ".join(lines[idx : min(len(lines), idx + 3)])
            if re.search(
                r'"cache-on-disk"\s*(?:to|,|=|:)\s*"yes"|cache-on-disk\s*=\s*yes\b',
                window_3,
                flags=re.IGNORECASE,
            ):
                violations.append(
                    f"{rel}:{lineno}: Forbidden libmpv `cache-on-disk` set to `yes` "
                    f"(must always remain `\"no\"` to prevent decrypted media spills to disk)."
                )

        # Rule 13: Forbid `multiple_requests=1` anywhere in app/src/
        if re.search(
            r'\bmultiple_requests\s*=\s*1\b|"multiple_requests"\s*(?:to|,|=|:)\s*"1"',
            code,
            flags=re.IGNORECASE,
        ):
            violations.append(
                f"{rel}:{lineno}: Forbidden `multiple_requests=1` option "
                f"(incompatible with `CryptLocalProxyServer` `Connection: close` + FIN framing)."
            )

        # Rule 14: Forbid `dev.jdtech.mpv.MPVLib` import or usage inside `ui/` or `MainActivity.kt`
        if is_ui_or_main and re.search(
            r"\bdev\.jdtech\.mpv(?:\.MPVLib|\.\*)?\b|\bMPVLib\b",
            code,
        ):
            violations.append(
                f"{rel}:{lineno}: Forbidden `dev.jdtech.mpv.MPVLib` reference inside `ui/` or "
                f"`MainActivity.kt` (must stay strictly isolated under `player/engine/`)."
            )


def _rel_display(path: Path, repo_root: Path) -> str:
    try:
        return path.relative_to(repo_root).as_posix()
    except ValueError:
        return path.as_posix()


def scan_mpv_config_builder(kt_files: list[Path], repo_root: Path = REPO_ROOT) -> list[str]:
    """Rule 12: Verify MpvConfigBuilder.kt explicitly sets `"cache-on-disk"` to `"no"`."""
    builders = [p for p in kt_files if p.name == "MpvConfigBuilder.kt"]
    if not builders:
        return [
            "app/src/**/MpvConfigBuilder.kt: Missing `MpvConfigBuilder.kt` "
            "(required to enforce explicit `\"cache-on-disk\"` -> `\"no\"`)."
        ]

    found: list[str] = []
    for builder_path in builders:
        rel = _rel_display(builder_path, repo_root)
        stripped_text = "\n".join(strip_kotlin_comments(builder_path.read_text(encoding="utf-8")))
        if not re.search(r'"cache-on-disk"\s*(?:to|,)\s*"no"', stripped_text):
            found.append(
                f"{rel}: Missing required explicit `\"cache-on-disk\"` set to `\"no\"` "
                f"in `MpvConfigBuilder.kt`."
            )
    return found


def scan_android_manifest(manifest_path: Path, repo_root: Path = REPO_ROOT) -> list[str]:
    """Rule 7: Fail if AndroidManifest.xml sets android:usesCleartextTraffic=\"true\"."""
    found: list[str] = []
    rel = _rel_display(manifest_path, repo_root)
    if not manifest_path.exists():
        return [f"{rel}: Missing required AndroidManifest.xml."]
    try:
        root = ET.parse(manifest_path).getroot()
    except ET.ParseError as exc:
        return [f"{rel}: Malformed XML ({exc})."]

    for elem in root.iter():
        for attr_key in (f"{ANDROID_NS}usesCleartextTraffic", "usesCleartextTraffic"):
            val = elem.attrib.get(attr_key)
            if val is not None and val.strip().lower() == "true":
                found.append(
                    f"{rel}: Forbidden `android:usesCleartextTraffic=\"true\"` on <{elem.tag}> "
                    f"(cleartext policy must be scoped via network_security_config.xml)."
                )
    return found


def scan_file_paths_xml(file_paths_xml: Path, repo_root: Path = REPO_ROOT) -> list[str]:
    """Rule 8: Fail if res/xml/file_paths.xml exposes '.', root, datastore, or openlist_crypt_tmp."""
    found: list[str] = []
    rel = _rel_display(file_paths_xml, repo_root)
    if not file_paths_xml.exists():
        return [f"{rel}: Missing required FileProvider file_paths.xml."]
    try:
        root = ET.parse(file_paths_xml).getroot()
    except ET.ParseError as exc:
        return [f"{rel}: Malformed XML ({exc})."]

    for elem in root.iter():
        if elem is root:
            continue
        tag = elem.tag.rsplit("}", 1)[-1]
        if tag == "root-path":
            found.append(
                f"{rel}: Forbidden `<root-path>` entry in FileProvider config."
            )
            continue

        raw_path = elem.attrib.get("path")
        raw_name = elem.attrib.get("name", "")
        if raw_path is None:
            continue
        stripped_path = raw_path.strip()
        normalized_segments = [
            seg for seg in stripped_path.replace("\\", "/").split("/") if seg
        ]
        if (
            stripped_path in ("", ".", "./", "/")
            or not normalized_segments
            or any(seg in (".", "..") for seg in normalized_segments)
        ):
            found.append(
                f"{rel}: Forbidden broad FileProvider path `{raw_path}` on <{tag} name=\"{raw_name}\"> "
                f"(must scope to explicit non-sensitive subdirectories)."
            )

        lower_path = stripped_path.lower()
        lower_name = raw_name.lower()
        for sensitive in ("datastore", "openlist_crypt_tmp"):
            if sensitive in lower_path or sensitive in lower_name:
                found.append(
                    f"{rel}: Forbidden exposure of `{sensitive}` via FileProvider "
                    f"<{tag} name=\"{raw_name}\" path=\"{raw_path}\">."
                )
    return found


def scan_network_security_config(config_path: Path, repo_root: Path = REPO_ROOT) -> list[str]:
    """Rule 9: Fail if network_security_config.xml trusts user CAs or cleartext inside <base-config>."""
    found: list[str] = []
    rel = _rel_display(config_path, repo_root)
    if not config_path.exists():
        return [f"{rel}: Missing required network_security_config.xml."]
    try:
        root = ET.parse(config_path).getroot()
    except ET.ParseError as exc:
        return [f"{rel}: Malformed XML ({exc})."]

    for base_cfg in root.iter("base-config"):
        cleartext = base_cfg.attrib.get("cleartextTrafficPermitted", "").strip().lower()
        if cleartext == "true":
            found.append(
                f"{rel}: Forbidden `cleartextTrafficPermitted=\"true\"` inside `<base-config>` "
                f"(cleartext must be limited to explicit loopback/.local `<domain-config>` entries)."
            )
        for cert in base_cfg.iter("certificates"):
            src = cert.attrib.get("src", "").strip().lower()
            if src == "user":
                found.append(
                    f"{rel}: Forbidden `<certificates src=\"user\" />` inside `<base-config>` "
                    f"(user-installed CAs may only be trusted inside `<debug-overrides>`)."
                )
    return found


def main() -> int:
    if not APP_JAVA_ROOT.exists():
        print(f"ERROR: Kotlin source root not found: {APP_JAVA_ROOT}", file=sys.stderr)
        return 1

    scanned_roots = [root for root in APP_JAVA_ROOTS if root.exists()]
    kt_files = sorted({p for root in scanned_roots for p in root.rglob("*.kt")})
    if not kt_files:
        print(f"ERROR: No Kotlin source files found under {APP_JAVA_ROOT}.", file=sys.stderr)
        return 1

    for kt_file in kt_files:
        scan_file(kt_file)

    violations.extend(scan_mpv_config_builder(kt_files))
    violations.extend(scan_android_manifest(ANDROID_MANIFEST_PATH))
    violations.extend(scan_file_paths_xml(FILE_PATHS_XML_PATH))
    violations.extend(scan_network_security_config(NETWORK_SECURITY_CONFIG_PATH))

    if violations:
        print(
            f"FAILED: {len(violations)} static Android safety guardrail violation(s) found:",
            file=sys.stderr,
        )
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1

    root_labels = ", ".join(_rel_display(r, REPO_ROOT) for r in scanned_roots)
    print(
        f"PASS: Static Android safety guardrails checked {len(kt_files)} Kotlin files "
        f"across [{root_labels}] and 3 XML security configs with 0 violations."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
