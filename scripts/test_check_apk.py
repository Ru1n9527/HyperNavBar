#!/usr/bin/env python3
"""Offline verifier regression tests. Synthetic fixtures/mock SDK tools are NOT real APK validation.

Run: python3 -m unittest discover -s scripts -p 'test_*.py' -v
No Gradle, SDK installation, network, device, keystore or credential access.
"""

from __future__ import annotations

import argparse
from contextlib import redirect_stderr
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

import check_apk as check


APP_ID = "io.github.kangkkkkkkk.hypernavbar"
ENTRY = "io.github.NotWayOut.MIUINavBar.MainHook"
ENTRY_DESCRIPTOR = "Lio/github/NotWayOut/MIUINavBar/MainHook;"
DEBUG_CERT = "12" * 32
BADGING = (
    f"package: name='{APP_ID}' versionCode='3' versionName='0.2.1-ci-test' platformBuildVersionCode='37'\n"
    "sdkVersion:'31'\ntargetSdkVersion:'35'\n"
)
PROPERTIES = "minApiVersion=102\ntargetApiVersion=102\nstaticScope=true\nautoHotReload=false\n"
SIGNATURE = (
    "Verifies\nVerified using v2 scheme (APK Signature Scheme v2): true\n"
    f"Signer #1 certificate SHA-256 digest: {DEBUG_CERT}\n"
)


def dex_class(name: str = ENTRY_DESCRIPTOR, parent: str = check.XPOSED_BASE, number: int = 0) -> str:
    return (f"Class #{number}            -\n"
            f"  Class descriptor  : '{name}'\n"
            "  Access flags      : 0x0001 (PUBLIC)\n"
            f"  Superclass        : '{parent}'\n"
            "  Interfaces        -\n  Static fields     -\n")


def expected_args() -> argparse.Namespace:
    return argparse.Namespace(application_id=APP_ID, version_code=3, version_name="0.2.1-ci-test",
                              min_sdk=31, target_sdk=35)


def write_apk(path: Path, *, properties: str = PROPERTIES, scope: str = "com.android.systemui\n",
              entry: str = ENTRY + "\n", omit: str | None = None, extra_dex: bool = False,
              duplicate: bool = False) -> None:
    records = {
        "AndroidManifest.xml": b"mock-binary-xml; interpreted only by mock aapt2",
        "classes.dex": b"mock-dex; interpreted only by mock dexdump",
        check.XPOSED_ROOT + "module.prop": properties.encode(),
        check.XPOSED_ROOT + "java_init.list": entry.encode(),
        check.XPOSED_ROOT + "scope.list": scope.encode(),
    }
    if extra_dex:
        records["classes2.dex"] = b"mock-secondary-dex"
    with zipfile.ZipFile(path, "w") as archive:
        for name, value in records.items():
            if name != omit:
                archive.writestr(name, value)
        if duplicate:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                archive.writestr(check.XPOSED_ROOT + "scope.list", scope)


class MetadataTests(unittest.TestCase):
    def test_valid_manifest(self) -> None:
        self.assertEqual(check.check_manifest(BADGING, expected_args())["min_sdk"], 31)

    def test_build_tools_37_min_sdk_record_and_ambiguous_alias(self) -> None:
        current = BADGING.replace("sdkVersion:'31'", "minSdkVersion:'31'")
        self.assertEqual(check.check_manifest(current, expected_args())["min_sdk"], 31)
        with self.assertRaises(check.CheckError):
            check.parse_badging(current + "sdkVersion:'31'\n")

    def test_every_manifest_expectation_is_enforced(self) -> None:
        for field, wrong in (("application_id", "wrong.app"), ("version_code", 4),
                             ("version_name", "wrong"), ("min_sdk", 30), ("target_sdk", 36)):
            with self.subTest(field=field):
                args = expected_args()
                setattr(args, field, wrong)
                with self.assertRaisesRegex(check.CheckError, field):
                    check.check_manifest(BADGING, args)

    def test_missing_and_ambiguous_manifest_records(self) -> None:
        for bad in ("", BADGING + BADGING, BADGING.replace("sdkVersion:'31'", "sdkVersion:'Preview'"),
                    BADGING.replace(" versionName='0.2.1-ci-test'", "")):
            with self.subTest(bad=bad), self.assertRaises(check.CheckError):
                check.parse_badging(bad)

    def test_required_module_properties(self) -> None:
        self.assertEqual(check.check_properties("# comment\n" + PROPERTIES), check.EXPECTED_PROPERTIES)
        for key, value in check.EXPECTED_PROPERTIES.items():
            for bad in (PROPERTIES.replace(f"{key}={value}\n", ""),
                        PROPERTIES.replace(f"{key}={value}", f"{key}=wrong")):
                with self.subTest(key=key, bad=bad), self.assertRaises(check.CheckError):
                    check.check_properties(bad)

    def test_duplicate_and_escaped_property_keys_fail(self) -> None:
        for bad in (PROPERTIES + "staticScope=false\n", PROPERTIES + "static\\Scope=true\n",
                    PROPERTIES + "staticScope:true\n"):
            with self.subTest(bad=bad), self.assertRaises(check.CheckError):
                check.check_properties(bad)


class DexTests(unittest.TestCase):
    def test_direct_inheritance(self) -> None:
        classes = check.parse_dexdump(dex_class())
        check.check_entry_hierarchy([ENTRY], classes)

    def test_indirect_inheritance(self) -> None:
        intermediate = "Lmodule/Base;"
        classes = check.parse_dexdump(dex_class(parent=intermediate) + dex_class(intermediate, number=1))
        check.check_entry_hierarchy([ENTRY], classes)

    def test_obfuscated_entry_is_checked_by_packaged_name(self) -> None:
        check.check_entry_hierarchy(["a.b"], check.parse_dexdump(dex_class("La/b;")))

    def test_reference_only_is_not_a_definition(self) -> None:
        with self.assertRaises(check.CheckError):
            check.parse_dexdump(f"strings: {ENTRY_DESCRIPTOR} {check.XPOSED_BASE}\n")
        with self.assertRaisesRegex(check.CheckError, "absent"):
            check.check_entry_hierarchy([ENTRY], {"Lother/Module;": check.XPOSED_BASE})

    def test_non_module_and_missing_parent(self) -> None:
        for parent in ("Ljava/lang/Object;", "Lmissing/Parent;"):
            with self.subTest(parent=parent), self.assertRaisesRegex(check.CheckError, "does not extend"):
                check.check_entry_hierarchy([ENTRY], {ENTRY_DESCRIPTOR: parent})

    def test_cycle_and_base_class_are_rejected(self) -> None:
        with self.assertRaisesRegex(check.CheckError, "cyclic"):
            check.check_entry_hierarchy([ENTRY], {ENTRY_DESCRIPTOR: ENTRY_DESCRIPTOR})
        with self.assertRaises(check.CheckError):
            check.check_entry_hierarchy(["io.github.libxposed.api.XposedModule"],
                                        {check.XPOSED_BASE: "Ljava/lang/Object;"})

    def test_duplicate_or_incomplete_class_output(self) -> None:
        for bad in (dex_class() + dex_class(), dex_class().replace("  Superclass", "  NotSuperclass")):
            with self.subTest(bad=bad), self.assertRaises(check.CheckError):
                check.parse_dexdump(bad)


class SignatureTests(unittest.TestCase):
    def test_unpinned_test_signature(self) -> None:
        self.assertEqual(check.check_signature(SIGNATURE, None), [DEBUG_CERT])

    def test_sdk_37_scheme_label_and_declared_signer_count(self) -> None:
        current = SIGNATURE.replace("Signer #1 certificate", "V3.0 Signer: certificate") + "Number of signers: 1\n"
        self.assertEqual(check.check_signature(current, DEBUG_CERT), [DEBUG_CERT])
        with self.assertRaises(check.CheckError):
            check.check_signature(current.replace("Number of signers: 1", "Number of signers: 2"), None)

    def test_pinned_production_signature(self) -> None:
        signature = SIGNATURE.replace(DEBUG_CERT, check.RELEASE_CERT_SHA256)
        self.assertEqual(check.check_signature(signature, check.RELEASE_CERT_SHA256), [check.RELEASE_CERT_SHA256])

    def test_wrong_certificate_and_multiple_signers_fail_pin(self) -> None:
        with self.assertRaises(check.CheckError):
            check.check_signature(SIGNATURE, check.RELEASE_CERT_SHA256)
        with self.assertRaises(check.CheckError):
            check.check_signature(SIGNATURE + f"Signer #2 certificate SHA-256 digest: {DEBUG_CERT}\n", DEBUG_CERT)

    def test_missing_verification_or_certificate(self) -> None:
        for bad in ("DOES NOT VERIFY\n", "Verifies\n", SIGNATURE.replace("Verifies", "DOES NOT VERIFY")):
            with self.subTest(bad=bad), self.assertRaises(check.CheckError):
                check.check_signature(bad, None)

    def test_fingerprint_syntax(self) -> None:
        self.assertEqual(check.certificate_digest(":".join(["AB"] * 32)), "ab" * 32)
        for bad in ("", "0" * 63, "g" * 64):
            with self.subTest(bad=bad), self.assertRaises(argparse.ArgumentTypeError):
                check.certificate_digest(bad)


class ZipFixtureTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.apk = Path(self.temp.name) / "fixture.apk"

    def test_packaged_metadata_and_actual_dex_path(self) -> None:
        write_apk(self.apk)
        with patch.object(check, "run_tool", return_value=dex_class()) as run:
            result = check.check_packaged_module(self.apk, "/mock/dexdump")
        self.assertEqual(result["entries"], [ENTRY])
        self.assertEqual(result["dex_class_count"], 1)
        self.assertEqual(Path(run.call_args.args[0][1]).name, "classes.dex")

    def test_missing_files_are_rejected(self) -> None:
        for missing in ("AndroidManifest.xml", "classes.dex", check.XPOSED_ROOT + "module.prop",
                        check.XPOSED_ROOT + "scope.list", check.XPOSED_ROOT + "java_init.list"):
            write_apk(self.apk, omit=missing)
            with self.subTest(missing=missing), self.assertRaises(check.CheckError):
                check.check_packaged_module(self.apk, "/unused")

    def test_scope_must_be_exact(self) -> None:
        for scope in ("", "android\n", "com.android.systemui\nandroid\n",
                      "com.android.systemui\ncom.android.systemui\n"):
            write_apk(self.apk, scope=scope)
            with self.subTest(scope=scope), self.assertRaisesRegex(check.CheckError, "scope.list"):
                check.check_packaged_module(self.apk, "/unused")

    def test_invalid_entries_and_duplicate_zip(self) -> None:
        for entry in ("", "# no entry\n", "invalid/name\n", ENTRY + "\n" + ENTRY + "\n"):
            write_apk(self.apk, entry=entry)
            with self.subTest(entry=entry), self.assertRaisesRegex(check.CheckError, "java_init.list"):
                check.check_packaged_module(self.apk, "/unused")
        write_apk(self.apk, duplicate=True)
        with self.assertRaisesRegex(check.CheckError, "duplicate ZIP"):
            check.check_packaged_module(self.apk, "/unused")

    def test_multidex_inheritance_and_duplicate_definitions(self) -> None:
        write_apk(self.apk, extra_dex=True)
        with patch.object(check, "run_tool", side_effect=[dex_class(parent="La/Base;"), dex_class("La/Base;")]):
            self.assertEqual(check.check_packaged_module(self.apk, "/mock/dexdump")["dex_class_count"], 2)
        with patch.object(check, "run_tool", return_value=dex_class()), self.assertRaisesRegex(check.CheckError, "across"):
            check.check_packaged_module(self.apk, "/mock/dexdump")


class CommandLineTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.apk = self.root / "fixture.apk"
        self.report = self.root / "report.json"
        write_apk(self.apk)
        self.executables = {}
        for name, output in (("aapt2", BADGING), ("dexdump", dex_class()), ("apksigner", SIGNATURE)):
            self.write_tool(name, output)
        self.command = [sys.executable, str(Path(check.__file__).resolve()), str(self.apk),
                        "--application-id", APP_ID, "--version-code", "3", "--version-name", "0.2.1-ci-test",
                        "--min-sdk", "31", "--target-sdk", "35", "--json-report", str(self.report)]
        for name, path in self.executables.items():
            self.command += [f"--{name}", str(path)]

    def write_tool(self, name: str, output: str, code: int = 0) -> None:
        path = self.root / name
        path.write_text(f"#!{sys.executable}\nimport sys\nsys.stdout.write({output!r})\nsys.exit({code})\n", encoding="utf-8")
        path.chmod(0o755)
        self.executables[name] = path

    def invoke(self, *extra: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(self.command + list(extra), capture_output=True, text=True, check=False, timeout=30)

    def test_end_to_end_mock_sdk_success(self) -> None:
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("TEST/UNPINNED", result.stdout)
        report = json.loads(self.report.read_text())
        self.assertTrue(report["ok"])
        self.assertFalse(report["certificate_pinned"])
        self.assertEqual(report["apk_sha256"], check.file_sha256(self.apk))

    def test_formal_pin_rejects_debug_fixture(self) -> None:
        result = self.invoke("--expected-cert-sha256", check.RELEASE_CERT_SHA256)
        self.assertEqual(result.returncode, 1)
        self.assertFalse(json.loads(self.report.read_text())["ok"])

    def test_formal_pin_accepts_only_expected_signer(self) -> None:
        self.write_tool("apksigner", SIGNATURE.replace(DEBUG_CERT, check.RELEASE_CERT_SHA256))
        result = self.invoke("--expected-cert-sha256", check.RELEASE_CERT_SHA256)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(json.loads(self.report.read_text())["certificate_pinned"])

    def test_each_sdk_failure_propagates(self) -> None:
        outputs = {"aapt2": BADGING, "dexdump": dex_class(), "apksigner": SIGNATURE}
        for name in outputs:
            self.write_tool(name, outputs[name], code=7)
            with self.subTest(name=name):
                result = self.invoke()
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"{name} failed", result.stderr)
                self.assertNotIn("Traceback", result.stderr)
            self.write_tool(name, outputs[name])

    def test_bad_zip_and_missing_apk_fail_cleanly(self) -> None:
        self.apk.write_bytes(b"not a ZIP")
        result = self.invoke()
        self.assertEqual(result.returncode, 1)
        self.assertNotIn("Traceback", result.stderr)
        self.apk.unlink()
        self.assertEqual(self.invoke().returncode, 1)

    def test_bad_arguments_are_usage_errors(self) -> None:
        for extra in (("--version-code", "zero"), ("--version-code", "0"),
                      ("--expected-cert-sha256", "not-a-fingerprint"), ("--application-id", "invalid"),
                      ("--version-name", ""), ("--min-sdk", "36"),
                      ("--build-tools-version", "../../outside")):
            with self.subTest(extra=extra):
                result = self.invoke(*extra)
                self.assertEqual(result.returncode, 2)
                self.assertNotIn("Traceback", result.stderr)

    def test_missing_expectations_are_rejected(self) -> None:
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as raised:
            check.parser().parse_args([str(self.apk)])
        self.assertEqual(raised.exception.code, 2)

    def test_missing_sdk_tool_and_report_overwrite_fail(self) -> None:
        self.assertEqual(self.invoke("--dexdump", str(self.root / "missing")).returncode, 1)
        before = self.apk.read_bytes()
        self.assertEqual(self.invoke("--json-report", str(self.apk)).returncode, 2)
        self.assertEqual(self.apk.read_bytes(), before)


if __name__ == "__main__":
    unittest.main()
