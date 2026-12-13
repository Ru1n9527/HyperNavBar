#!/usr/bin/env python3
"""Verify the *built* APK using Android SDK aapt2, dexdump and apksigner.

Python 3.10+ standard library only; no APK/pip libraries or signing credentials.
Checks the binary manifest, packaged libxposed descriptors, actual DEX class
hierarchy (including indirect inheritance/multidex) and cryptographic signature.
A passing check without --expected-cert-sha256 is NOT a production-key check.

Formal release example (supply the release's expected version, not one read from
its output-metadata.json or the APK being checked):
  python3 scripts/check_apk.py app/build/outputs/apk/release/app-release.apk \
    --application-id io.github.kangkkkkkkk.hypernavbar \
    --version-code 7 --version-name 0.2.5 --min-sdk 31 --target-sdk 35 \
    --expected-cert-sha256 \
    0b656bfc9e415b6d78453bdee30db17ab64d6cdcb9a4329393f5dd7ac6639c39

For an intentionally debug-signed CI/test release, omit the certificate pin and
use that test build's expected version. Never promote it to a GitHub Release.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile


RELEASE_CERT_SHA256 = "0b656bfc9e415b6d78453bdee30db17ab64d6cdcb9a4329393f5dd7ac6639c39"
XPOSED_BASE = "Lio/github/libxposed/api/XposedModule;"
XPOSED_ROOT = "META-INF/xposed/"
EXPECTED_PROPERTIES = {
    "minApiVersion": "102",
    "targetApiVersion": "102",
    "staticScope": "true",
    "autoHotReload": "false",
}
JAVA_NAME = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*")
DEX_NAME = re.compile(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex")
MAX_DESCRIPTOR_BYTES = 64 * 1024
MAX_DEX_BYTES = 256 * 1024 * 1024
MAX_TOTAL_DEX_BYTES = 512 * 1024 * 1024
MAX_TOOL_OUTPUT_BYTES = 128 * 1024 * 1024


class CheckError(Exception):
    """An invalid artifact, unavailable SDK tool, or failed verification."""


def positive_int(text: str) -> int:
    if not re.fullmatch(r"[0-9]+", text) or not 1 <= int(text) <= 2_100_000_000:
        raise argparse.ArgumentTypeError("must be an integer in 1..2100000000")
    return int(text)


def certificate_digest(text: str) -> str:
    normalized = text.replace(":", "").lower()
    if not re.fullmatch(r"[0-9a-f]{64}", normalized):
        raise argparse.ArgumentTypeError("expected a SHA-256 fingerprint (64 hex digits, optional colons)")
    return normalized


def application_id(text: str) -> str:
    if not JAVA_NAME.fullmatch(text) or "." not in text:
        raise argparse.ArgumentTypeError("expected a dotted Android application ID")
    return text


def nonempty_version(text: str) -> str:
    if not text.strip() or any(ord(char) < 32 or ord(char) == 127 for char in text):
        raise argparse.ArgumentTypeError("version name must be nonempty and contain no control characters")
    return text


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    result.add_argument("apk", type=Path, help="final signed APK, not an AAB or source tree")
    result.add_argument("--application-id", type=application_id, required=True)
    result.add_argument("--version-code", type=positive_int, required=True)
    result.add_argument("--version-name", type=nonempty_version, required=True)
    result.add_argument("--min-sdk", type=positive_int, required=True)
    result.add_argument("--target-sdk", type=positive_int, required=True)
    result.add_argument("--expected-cert-sha256", type=certificate_digest,
                        help="REQUIRED for formal release review; CI debug packages must omit this pin")
    result.add_argument("--sdk-root", type=Path,
                        default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"))
    result.add_argument("--build-tools-version", default="37.0.0")
    for tool in ("aapt2", "dexdump", "apksigner"):
        result.add_argument(f"--{tool}", type=Path, help=f"explicit {tool} executable (overrides SDK discovery)")
    result.add_argument("--json-report", type=Path, help="write a machine-readable success/failure report")
    return result


def resolve_tool(args: argparse.Namespace, name: str) -> str:
    explicit = getattr(args, name)
    if explicit is not None:
        candidate = explicit
    elif args.sdk_root is not None:
        candidate = Path(args.sdk_root) / "build-tools" / args.build_tools_version / name
    else:
        found = shutil.which(name)
        if found is None:
            raise CheckError(f"SDK tool {name} is missing; set --sdk-root or --{name}")
        candidate = Path(found)
    if not candidate.is_file() or not os.access(candidate, os.X_OK):
        raise CheckError(f"SDK tool {name} is missing/not executable: {candidate}")
    return str(candidate.resolve())


def run_tool(command: list[str]) -> str:
    # File-backed output prevents dexdump on a large APK from filling a PIPE in memory.
    # Do not print arbitrary manifest/tool output (or certificate subjects) into CI logs.
    with tempfile.TemporaryFile() as stdout, tempfile.TemporaryFile() as stderr:
        try:
            completed = subprocess.run(command, stdout=stdout, stderr=stderr, timeout=180, check=False)
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise CheckError(f"{Path(command[0]).name} could not complete ({type(exc).__name__})") from exc
        if completed.returncode != 0:
            raise CheckError(f"{Path(command[0]).name} failed verification (exit {completed.returncode})")
        if stdout.tell() > MAX_TOOL_OUTPUT_BYTES or stderr.tell() > MAX_TOOL_OUTPUT_BYTES:
            raise CheckError(f"{Path(command[0]).name} output exceeded the safety limit")
        stdout.seek(0)
        try:
            return stdout.read().decode("utf-8")
        except UnicodeDecodeError as exc:
            raise CheckError(f"{Path(command[0]).name} returned invalid UTF-8") from exc


def parse_badging(output: str) -> dict[str, str | int]:
    package_lines = [line for line in output.splitlines() if line.startswith("package: ")]
    if len(package_lines) != 1:
        raise CheckError("aapt2 did not return exactly one manifest package record")
    values: dict[str, str | int] = {}
    for source, target in (("name", "application_id"), ("versionCode", "version_code"),
                           ("versionName", "version_name")):
        matches = re.findall(r"(?:^|\s)" + source + r"='([^']*)'(?=\s|$)", package_lines[0])
        if len(matches) != 1:
            raise CheckError(f"missing/ambiguous manifest {source}")
        value = matches[0]
        if source == "versionCode":
            if not value.isascii() or not value.isdecimal():
                raise CheckError("manifest versionCode is not a decimal integer")
            values[target] = int(value)
        else:
            values[target] = value
    # New build-tools emit minSdkVersion; older aapt2 uses sdkVersion. Both identify
    # the same single record, so reject an output containing both as ambiguous.
    for source, target in (("(?:minSdkVersion|sdkVersion)", "min_sdk"), ("targetSdkVersion", "target_sdk")):
        matches = re.findall(r"^" + source + r":'([0-9]+)'\s*$", output, re.MULTILINE)
        if len(matches) != 1:
            raise CheckError(f"missing/ambiguous numeric manifest {source}")
        values[target] = int(matches[0])
    return values


def check_manifest(output: str, args: argparse.Namespace) -> dict[str, str | int]:
    actual = parse_badging(output)
    for field in ("application_id", "version_code", "version_name", "min_sdk", "target_sdk"):
        if actual[field] != getattr(args, field):
            raise CheckError(f"manifest {field} differs from the explicitly supplied expectation")
    return actual


def useful_lines(text: str) -> list[str]:
    return [line.strip() for line in text.splitlines()
            if line.strip() and not line.lstrip().startswith(("#", "!"))]


def check_properties(text: str) -> dict[str, str]:
    properties: dict[str, str] = {}
    for line in useful_lines(text):
        # Project descriptors deliberately use plain, unescaped key=value lines.
        # Reject duplicate/escaped keys rather than disagree with the runtime parser.
        match = re.fullmatch(r"([A-Za-z][A-Za-z0-9]*)\s*=\s*([^\\]*)", line)
        if match is None:
            raise CheckError("module.prop must use simple, unescaped key=value records")
        key, value = match.groups()
        if key in properties:
            raise CheckError(f"duplicate module.prop key: {key}")
        properties[key] = value.strip()
    for key, expected in EXPECTED_PROPERTIES.items():
        if properties.get(key) != expected:
            raise CheckError(f"module.prop {key} must be {expected}")
    return properties


def read_descriptor(archive: zipfile.ZipFile, name: str) -> str:
    try:
        info = archive.getinfo(XPOSED_ROOT + name)
    except KeyError as exc:
        raise CheckError(f"missing packaged {XPOSED_ROOT + name}") from exc
    if info.file_size > MAX_DESCRIPTOR_BYTES:
        raise CheckError(f"oversized packaged {name}")
    try:
        return archive.read(info).decode("utf-8")
    except UnicodeDecodeError as exc:
        raise CheckError(f"{name} is not UTF-8") from exc


def parse_dexdump(output: str) -> dict[str, str | None]:
    """Read SDK dexdump's class definitions, NOT arbitrary DEX strings/references."""
    classes: dict[str, str | None] = {}
    descriptor: str | None = None
    superclass: str | None = None
    in_class = False

    def finish_class() -> None:
        if not in_class:
            return
        if descriptor is None or (superclass is None and descriptor != "Ljava/lang/Object;"):
            raise CheckError("dexdump returned an incomplete class definition")
        if descriptor in classes:
            raise CheckError("duplicate DEX class definition")
        classes[descriptor] = superclass

    for line in output.splitlines():
        if re.match(r"^Class #[0-9]+\b", line):
            finish_class()
            in_class, descriptor, superclass = True, None, None
        elif in_class:
            match = re.fullmatch(r"\s*Class descriptor\s*:\s*'(L[^;'\s]+;)'\s*", line)
            if match:
                if descriptor is not None:
                    raise CheckError("ambiguous DEX class descriptor")
                descriptor = match[1]
            match = re.fullmatch(r"\s*Superclass\s*:\s*'(L[^;'\s]+;)'\s*", line)
            if match:
                if superclass is not None:
                    raise CheckError("ambiguous DEX superclass")
                superclass = match[1]
    finish_class()
    if not classes:
        raise CheckError("dexdump returned no class definitions")
    return classes


def check_entry_hierarchy(entries: list[str], classes: dict[str, str | None]) -> None:
    for entry in entries:
        descriptor = "L" + entry.replace(".", "/") + ";"
        if descriptor not in classes:
            raise CheckError(f"java_init.list entry is absent from DEX definitions: {entry}")
        seen: set[str] = set()
        current = descriptor
        while current != XPOSED_BASE:
            if current in seen:
                raise CheckError(f"cyclic superclass chain for java_init.list entry: {entry}")
            seen.add(current)
            parent = classes.get(current)
            if parent is None:
                raise CheckError(f"java_init.list entry does not extend XposedModule: {entry}")
            current = parent
        if descriptor == XPOSED_BASE:
            raise CheckError("java_init.list must name a module subclass, not XposedModule itself")


def check_packaged_module(apk: Path, dexdump: str) -> dict[str, object]:
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise CheckError("APK contains duplicate ZIP entry names")
        if "AndroidManifest.xml" not in names:
            raise CheckError("APK has no AndroidManifest.xml")
        properties = check_properties(read_descriptor(archive, "module.prop"))
        scopes = useful_lines(read_descriptor(archive, "scope.list"))
        if scopes != ["com.android.systemui"]:
            raise CheckError("scope.list must contain only one entry: com.android.systemui")
        entries = useful_lines(read_descriptor(archive, "java_init.list"))
        if not entries or len(entries) != len(set(entries)) or any(not JAVA_NAME.fullmatch(e) for e in entries):
            raise CheckError("java_init.list must contain unique, nonempty Java class names")
        dex_files = sorted((info for info in archive.infolist() if DEX_NAME.fullmatch(info.filename)),
                           key=lambda info: info.filename)
        if not dex_files or "classes.dex" not in names:
            raise CheckError("APK contains no primary classes.dex")
        if any(info.file_size > MAX_DEX_BYTES for info in dex_files):
            raise CheckError("DEX entry exceeds the safety limit")
        if sum(info.file_size for info in dex_files) > MAX_TOTAL_DEX_BYTES:
            raise CheckError("total DEX data exceeds the safety limit")
        classes: dict[str, str | None] = {}
        with tempfile.TemporaryDirectory(prefix="hypernavbar-check-") as directory:
            for info in dex_files:
                # Canonical root-level names only; never extractall an untrusted ZIP.
                path = Path(directory) / info.filename
                with archive.open(info) as source, path.open("wb") as target:
                    shutil.copyfileobj(source, target)
                definitions = parse_dexdump(run_tool([dexdump, str(path)]))
                if classes.keys() & definitions.keys():
                    raise CheckError("duplicate DEX class across APK dex files")
                classes.update(definitions)
        check_entry_hierarchy(entries, classes)
        return {"properties": properties, "scope": scopes, "entries": entries,
                "dex_files": [info.filename for info in dex_files], "dex_class_count": len(classes)}


def check_signature(output: str, expected: str | None) -> list[str]:
    if not re.search(r"^Verifies\s*$", output, re.MULTILINE):
        raise CheckError("apksigner did not confirm signature verification")
    # SDK 37 labels the selected scheme (e.g. "V3.0 Signer:"), while earlier
    # apksigner versions emit "Signer #1". Never match public-key digests.
    signer_matches = re.findall(
        r"^(Signer #[0-9]+|V[0-9]+(?:\.[0-9]+)? Signer(?: #[0-9]+)?:) certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$",
        output, re.MULTILINE,
    )
    counts = re.findall(r"^Number of signers: ([0-9]+)\s*$", output, re.MULTILINE)
    if counts and (len(counts) != 1 or int(counts[0]) != len(signer_matches)):
        raise CheckError("apksigner signer count differs from reported certificates")
    if not signer_matches or len({number for number, _ in signer_matches}) != len(signer_matches):
        raise CheckError("apksigner returned missing/ambiguous signer certificates")
    fingerprints = [digest.lower() for _, digest in signer_matches]
    if expected is not None and fingerprints != [expected]:
        raise CheckError("APK signer certificate does not match the required single production signer")
    return fingerprints


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def verify(args: argparse.Namespace) -> dict[str, object]:
    if not args.apk.is_file():
        raise CheckError("APK does not exist or is not a regular file")
    tools = {name: resolve_tool(args, name) for name in ("aapt2", "dexdump", "apksigner")}
    apk = args.apk.resolve()
    before_hash = file_sha256(apk)
    manifest = check_manifest(run_tool([tools["aapt2"], "dump", "badging", str(apk)]), args)
    module = check_packaged_module(apk, tools["dexdump"])
    certificates = check_signature(run_tool([tools["apksigner"], "verify", "--verbose", "--print-certs", str(apk)]),
                                   args.expected_cert_sha256)
    if file_sha256(apk) != before_hash:
        raise CheckError("APK changed during verification")
    return {"ok": True, "apk": str(apk), "apk_sha256": before_hash, "manifest": manifest,
            "xposed": module, "signer_sha256": certificates,
            "certificate_pinned": args.expected_cert_sha256 is not None}


def main(argv: list[str] | None = None) -> int:
    arguments = parser()
    args = arguments.parse_args(argv)
    if args.min_sdk > args.target_sdk:
        arguments.error("--min-sdk must not exceed --target-sdk")
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:[-.A-Za-z0-9]*)", args.build_tools_version):
        arguments.error("--build-tools-version must be an SDK build-tools version")
    if args.json_report is not None:
        protected_paths = [args.apk, args.aapt2, args.dexdump, args.apksigner]
        if any(path is not None and args.json_report.resolve() == path.resolve() for path in protected_paths):
            arguments.error("--json-report must not overwrite the APK or an SDK executable")
    try:
        result = verify(args)
    except (CheckError, OSError, ValueError, zipfile.BadZipFile, RuntimeError) as exc:
        result = {"ok": False, "error": str(exc)}
    if args.json_report is not None:
        try:
            args.json_report.parent.mkdir(parents=True, exist_ok=True)
            args.json_report.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        except OSError as exc:
            print(f"FAIL: could not write verification report ({type(exc).__name__})", file=sys.stderr)
            return 1
    if not result["ok"]:
        print(f"FAIL: {result['error']}", file=sys.stderr)
        return 1
    print("PASS: manifest, libxposed descriptors, DEX entry hierarchy and APK signature verified.")
    if result["certificate_pinned"]:
        print("Signer matches the explicitly required certificate SHA-256.")
    else:
        print("TEST/UNPINNED: no production certificate was required; this is not a formal release approval.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
