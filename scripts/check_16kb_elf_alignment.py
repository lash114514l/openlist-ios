#!/usr/bin/env python3
"""Verify Android 15+ 16 KB ELF page-size alignment for 64-bit native libraries in APKs/AARs.

Inspects all `lib/arm64-v8a/*.so`, `lib/x86_64/*.so`, `jni/arm64-v8a/*.so`, and
`jni/x86_64/*.so` entries inside one or more `.apk` / `.aar` archives, executes
`readelf -l` on each extracted shared library, and fails if any `PT_LOAD`
program header has `Align < 0x4000` (16,384 bytes).
"""

from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

MIN_ALIGN_BYTES = 0x4000  # 16,384 bytes (16 KB)
TARGET_64BIT_ABIS = ("arm64-v8a", "x86_64")
NATIVE_PREFIXES = ("lib/", "jni/")
HEX_OR_DEC_RE = re.compile(r"^(?:0x[0-9a-fA-F]+|\d+)$")


@dataclass
class AbiStats:
    file_count: int = 0
    total_bytes: int = 0
    failed_files: list[str] = field(default_factory=list)


def find_readelf() -> str | None:
    return shutil.which("readelf") or shutil.which("llvm-readelf")


def parse_load_alignments(readelf_output: str) -> list[int]:
    """Parse all PT_LOAD Align values from `readelf -l` (wide or wrapped output)."""
    alignments: list[int] = []
    lines = readelf_output.splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if re.match(r"^LOAD\b", stripped):
            tokens = stripped.split()
            # Wide output (`readelf -lW`): LOAD Offset VirtAddr PhysAddr FileSiz MemSiz Flg Align
            # Wrapped output (`readelf -l`): LOAD Offset VirtAddr PhysAddr
            #                                FileSiz MemSiz Flg Align
            if len(tokens) >= 8 and HEX_OR_DEC_RE.match(tokens[-1]):
                alignments.append(int(tokens[-1], 0))
            elif i + 1 < len(lines):
                next_tokens = lines[i + 1].strip().split()
                if next_tokens and HEX_OR_DEC_RE.match(next_tokens[-1]):
                    alignments.append(int(next_tokens[-1], 0))
                    i += 1
        i += 1
    return alignments


def classify_native_entry(member_name: str) -> tuple[str, bool] | None:
    """Return `(abi, is_64bit)` if `member_name` is a native `.so` entry, else `None`."""
    normalized = member_name.replace("\\", "/")
    if not normalized.endswith(".so"):
        return None
    for prefix in NATIVE_PREFIXES:
        if normalized.startswith(prefix):
            parts = normalized.split("/")
            if len(parts) == 3 and parts[1] and parts[2]:
                abi = parts[1]
                return abi, abi in TARGET_64BIT_ABIS
    return None


def inspect_elf_alignment(readelf_bin: str, so_path: Path) -> tuple[list[int], str | None]:
    """Run `readelf -l` on `so_path` and return `(alignments, error_message)`."""
    proc = subprocess.run(
        [readelf_bin, "-lW", str(so_path)],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        # Fallback to plain `-l` if a non-GNU readelf rejects `-lW`.
        proc = subprocess.run(
            [readelf_bin, "-l", str(so_path)],
            capture_output=True,
            text=True,
            check=False,
        )
    if proc.returncode != 0:
        err = (proc.stderr or proc.stdout).strip() or f"exit code {proc.returncode}"
        return [], f"readelf failed: {err}"

    alignments = parse_load_alignments(proc.stdout)
    if not alignments:
        return [], "no PT_LOAD program headers found"
    return alignments, None


def check_archive(
    archive_path: Path,
    readelf_bin: str,
    require_native: bool,
) -> tuple[bool, int, list[str]]:
    """Inspect one APK/AAR archive. Returns `(archive_passed, count_64bit_so, failures)`."""
    failures: list[str] = []
    if not archive_path.is_file():
        msg = f"{archive_path}: archive not found"
        print(f"[FAIL] {msg}", file=sys.stderr)
        return False, 0, [msg]

    if not zipfile.is_zipfile(archive_path):
        msg = f"{archive_path}: not a valid zip/APK/AAR archive"
        print(f"[FAIL] {msg}", file=sys.stderr)
        return False, 0, [msg]

    abi_stats_64: dict[str, AbiStats] = {}
    abi_stats_other: dict[str, AbiStats] = {}
    total_64bit_so = 0
    total_any_so = 0

    with tempfile.TemporaryDirectory(prefix="check_16kb_elf_") as tmp_dir:
        tmp_root = Path(tmp_dir)
        with zipfile.ZipFile(archive_path, "r") as zf:
            for info in zf.infolist():
                if info.is_dir():
                    continue
                classified = classify_native_entry(info.filename)
                if classified is None:
                    continue
                abi, is_64bit = classified
                total_any_so += 1

                if not is_64bit:
                    other = abi_stats_other.setdefault(abi, AbiStats())
                    other.file_count += 1
                    other.total_bytes += info.file_size
                    continue

                total_64bit_so += 1
                stats = abi_stats_64.setdefault(abi, AbiStats())
                stats.file_count += 1
                stats.total_bytes += info.file_size

                extracted = tmp_root / info.filename
                extracted.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(info, "r") as src, extracted.open("wb") as dst:
                    shutil.copyfileobj(src, dst)

                alignments, err = inspect_elf_alignment(readelf_bin, extracted)
                if err is not None:
                    detail = f"{archive_path.name}::{info.filename}: {err}"
                    stats.failed_files.append(detail)
                    failures.append(detail)
                    continue

                bad = [align for align in alignments if align < MIN_ALIGN_BYTES]
                if bad:
                    bad_hex = ", ".join(hex(a) for a in bad)
                    all_hex = ", ".join(hex(a) for a in alignments)
                    detail = (
                        f"{archive_path.name}::{info.filename}: PT_LOAD Align {bad_hex} < "
                        f"{hex(MIN_ALIGN_BYTES)} (all LOAD aligns: [{all_hex}])"
                    )
                    stats.failed_files.append(detail)
                    failures.append(detail)

    lower_name = archive_path.name.lower()
    expects_64bit_by_name = any(
        token in lower_name for token in ("arm64-v8a", "x86_64", "universal")
    )
    if require_native and total_any_so == 0:
        failures.append(
            f"{archive_path.name}: --require-native set, but archive contains 0 native .so files"
        )
    elif require_native and expects_64bit_by_name and total_64bit_so == 0:
        failures.append(
            f"{archive_path.name}: --require-native set and filename indicates 64-bit/universal "
            f"packaging, but 0 64-bit .so files were found"
        )

    archive_passed = len(failures) == 0
    status = "PASS" if archive_passed else "FAIL"
    print(f"=== {archive_path} [{status}] ===")
    if abi_stats_64:
        for abi in sorted(abi_stats_64):
            s = abi_stats_64[abi]
            abi_status = "PASS" if not s.failed_files else "FAIL"
            mib = s.total_bytes / (1024 * 1024)
            print(
                f"  64-bit {abi:12s}: {s.file_count:2d} .so files, "
                f"{s.total_bytes:>11,d} B ({mib:5.2f} MiB) -> {abi_status}"
            )
    else:
        print("  64-bit ABIs        : 0 .so files")

    if abi_stats_other:
        for abi in sorted(abi_stats_other):
            s = abi_stats_other[abi]
            mib = s.total_bytes / (1024 * 1024)
            print(
                f"  32-bit {abi:12s}: {s.file_count:2d} .so files, "
                f"{s.total_bytes:>11,d} B ({mib:5.2f} MiB) -> N/A (32-bit ABI)"
            )

    for fail in failures:
        print(f"  ERROR: {fail}", file=sys.stderr)

    return archive_passed, total_64bit_so, failures


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "Check Android 15+ 16 KB ELF LOAD segment alignment (Align >= 0x4000) "
            "for all 64-bit (arm64-v8a, x86_64) shared libraries inside APK/AAR archives."
        )
    )
    parser.add_argument(
        "--require-native",
        action="store_true",
        help=(
            "Fail if zero 64-bit .so libraries are found across the inspected archives, "
            "or if any inspected archive contains zero native .so libraries."
        ),
    )
    parser.add_argument(
        "archives",
        nargs="+",
        type=Path,
        help="One or more .apk or .aar archive paths to verify.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv if argv is not None else sys.argv[1:])
    readelf_bin = find_readelf()
    if readelf_bin is None:
        print(
            "ERROR: Neither `readelf` nor `llvm-readelf` was found on PATH.",
            file=sys.stderr,
        )
        return 1

    all_passed = True
    grand_total_64bit_so = 0
    total_failures = 0

    for archive in args.archives:
        passed, count_64bit, failures = check_archive(
            archive_path=archive,
            readelf_bin=readelf_bin,
            require_native=args.require_native,
        )
        grand_total_64bit_so += count_64bit
        if not passed:
            all_passed = False
            total_failures += len(failures)

    if args.require_native and grand_total_64bit_so == 0:
        all_passed = False
        total_failures += 1
        print(
            "ERROR: --require-native set, but 0 64-bit (arm64-v8a/x86_64) .so files were "
            "found across all inspected archives.",
            file=sys.stderr,
        )

    if not all_passed:
        print(
            f"FAILED: 16 KB ELF alignment check reported {total_failures} failure(s) "
            f"across {len(args.archives)} archive(s) ({grand_total_64bit_so} 64-bit .so checked).",
            file=sys.stderr,
        )
        return 1

    print(
        f"PASS: 16 KB ELF alignment verified for {grand_total_64bit_so} 64-bit .so file(s) "
        f"across {len(args.archives)} archive(s) (all PT_LOAD Align >= {hex(MIN_ALIGN_BYTES)})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
