"""Unit tests for the Magisk module packager and boot hook."""

from __future__ import annotations

import os
import stat
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

try:
    from ._support import ensure_tools_on_path
except ImportError:
    from _support import ensure_tools_on_path

ensure_tools_on_path()

import build_magisk_module as builder


class MagiskModuleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.apk = self.root / "bridge.apk"
        self.apk.write_bytes(b"synthetic test APK")
        self.output = self.root / "module.zip"
        self.template = self.root / "template"
        for name in builder.MODULE_FILES:
            path = self.template / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("version=0.1.0\nversionCode=1\n" if name == "module.prop" else "fixture")

    def build(self):
        with patch.object(builder, "apk_identity", return_value=("0.2.427", "627")):
            return builder.package(self.apk, self.output, self.template)

    def test_exact_inventory_and_version_from_apk(self):
        self.build()
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(set(archive.namelist()), {*builder.MODULE_FILES, builder.APK_ENTRY})
            self.assertEqual(archive.read("module.prop"), b"version=0.2.427\nversionCode=627\n")
            self.assertEqual(archive.read(builder.APK_ENTRY), self.apk.read_bytes())

    def test_packages_executable_boot_hook(self):
        script = self.template / "service.sh"
        script.write_text("#!/system/bin/sh\n")
        self.build()
        with zipfile.ZipFile(self.output) as archive:
            self.assertIn("service.sh", archive.namelist())
            hook = archive.getinfo("service.sh")
            self.assertEqual(stat.S_IMODE(hook.external_attr >> 16), 0o755)
            self.assertEqual(archive.read(hook), script.read_bytes())

    def test_rebuild_removes_stale_entries_and_is_reproducible(self):
        with zipfile.ZipFile(self.output, "w") as archive:
            archive.writestr("private-old.log", "must not survive")
        self.build()
        first = self.output.read_bytes()
        self.build()
        self.assertEqual(first, self.output.read_bytes())
        with zipfile.ZipFile(self.output) as archive:
            self.assertNotIn("private-old.log", archive.namelist())

    def test_signature_failure_keeps_previous_archive(self):
        self.output.write_bytes(b"previous")
        with patch.object(builder, "apk_identity", side_effect=subprocess.CalledProcessError(1, "apksigner")):
            with self.assertRaises(subprocess.CalledProcessError):
                builder.package(self.apk, self.output, self.template)
        self.assertEqual(self.output.read_bytes(), b"previous")

    def test_linked_template_entry_is_rejected(self):
        path = self.template / "sepolicy.rule"
        path.unlink()
        path.symlink_to(self.apk)
        with self.assertRaises(ValueError):
            self.build()

    def test_wrong_apk_package_is_rejected(self):
        result = subprocess.CompletedProcess([], 0, "package: name='other.app' versionCode='1' versionName='1.0'")
        with patch.object(builder, "android_tools", return_value=(Path("aapt"), Path("apksigner"))), \
                patch.object(builder.subprocess, "run", return_value=result):
            with self.assertRaises(ValueError):
                builder.apk_identity(self.apk)

    def test_build_tool_resolves_windows_extensions(self):
        tools_dir = self.root / "build-tools"
        tools_dir.mkdir()
        aapt = tools_dir / "aapt.exe"
        apksigner = tools_dir / "apksigner.bat"
        aapt.write_bytes(b"")
        apksigner.write_bytes(b"")
        self.assertEqual(builder.build_tool(tools_dir, "aapt"), aapt)
        self.assertEqual(builder.build_tool(tools_dir, "apksigner"), apksigner)
        with self.assertRaises(ValueError):
            builder.build_tool(tools_dir, "missing")

    def test_sepolicy_covers_exclusive_and_shared_hci_for_each_root_domain(self):
        rules = (builder.ROOT / "apple-watch-bridge/tool/magisk_module/sepolicy.rule").read_text()
        active = [line.split() for line in rules.splitlines()
                  if line.strip() and not line.lstrip().startswith("#")]
        for words in active:
            self.assertEqual(words[0], "allow", words)
            self.assertNotIn("hwbinder", words, "hwbinder is not an SELinux class; /dev/hwbinder uses binder")
        statements = {" ".join(words) for words in active}
        for domain in ("magisk", "ksu"):
            for rule in (
                    f"allow {domain} hal_bluetooth_hwservice hwservice_manager find",
                    f"allow {domain} hal_bluetooth_server binder {{ call transfer }}",
                    f"allow hal_bluetooth_server {domain} binder {{ call transfer }}",
                    f"allow {domain} hal_bluetooth_hwservice hwservice_manager {{ find add }}",
                    f"allow {domain} hidl_manager_hwservice hwservice_manager find",
                    f"allow hwservicemanager {domain} binder {{ call transfer }}",
                    f"allow bluetooth {domain} binder {{ call transfer }}",
                    f"allow {domain} bluetooth binder {{ call transfer }}"):
                self.assertIn(rule, statements)
        # APatch's domain is unverified, so its rules ship commented out.
        self.assertFalse(any(words[1] == "su" or words[2] == "su" for words in active))
        self.assertIn("# allow su hal_bluetooth_hwservice hwservice_manager { find add }", rules)


class MagiskBootHookTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.xbin = self.root / "xbin"
        self.xbin.mkdir(mode=0o750)
        (self.xbin / "magisk").touch(mode=0o755)
        (self.xbin / "su").symlink_to("./magisk")
        self.mounts = self.root / "mountinfo"
        self.mountinfo = (f"680 39 0:23 {self.xbin} {self.xbin} ro,relatime shared:13 - tmpfs magisk rw,seclabel\n"
                          "450 39 0:23 /priv-app /priv-app ro,relatime shared:13 - tmpfs magisk rw,seclabel\n")
        self.mounts.write_text(self.mountinfo)
        self.calls = self.root / "calls"
        self.appops = self.root / "appops"
        self.shim_bin = None
        if subprocess.run(["stat", "-c", "%a", str(self.xbin)],
                          capture_output=True).returncode != 0:
            self.shim_bin = self.root / "shim-bin"
            self.shim_bin.mkdir()
            stat_shim = self.shim_bin / "stat"
            stat_shim.write_text(
                f"#!{sys.executable}\n"
                "import os, sys\n"
                "if len(sys.argv) == 4 and sys.argv[1] == '-c' and sys.argv[2] == '%a':\n"
                "    print(format(os.stat(sys.argv[3]).st_mode & 0o7777, 'o'))\n"
                "    sys.exit(0)\n"
                "sys.exit(2)\n"
            )
            stat_shim.chmod(0o755)
        mount = self.root / "mount"
        mount.write_text('''#!/bin/sh
printf '%s %s\\n' "$2" "$(stat -c %a "$3")" >> "$CALLS"
[ "$2" != "${FAIL_MOUNT:-}" ] || exit 1
case "$2" in
    remount,bind,rw,relatime) access=rw ;;
    remount,bind,ro,relatime) access=ro ;;
    *) exit 1 ;;
esac
awk -v path="$3" -v access="$access" '$5 == path {sub(/^(rw|ro),/, access ",", $6)} {print}' \
    "$MOUNTINFO" > "$MOUNTINFO.next" && mv "$MOUNTINFO.next" "$MOUNTINFO" || exit 1
if [ "$access" = rw ] && [ -n "${INTERRUPT:-}" ]; then
    kill -TERM "$HOOK_PID"
fi
''')
        mount.chmod(0o755)

    def run_hook(self, status=0, **env):
        script = builder.ROOT / "apple-watch-bridge/tool/magisk_module/service.sh"
        # Redirect only fixed Android paths into this fixture; chmod is real.
        body = (script.read_text().replace("/system/xbin", str(self.xbin))
                .replace("/proc/self/mountinfo", str(self.mounts))
                .replace("/data/adb/magisk/busybox mount", str(self.root / "mount"))
                .replace("/system/bin/mount", str(self.root / "mount")))
        shims = """getprop() { [ "$1" = sys.boot_completed ] && printf '%s\\n' 1; }
cmd() { printf '%s\\n' "$*" >> "$APPOPS"; }
"""
        run_env = {**os.environ, "CALLS": str(self.calls), "APPOPS": str(self.appops),
                   "MOUNTINFO": str(self.mounts), **env}
        if self.shim_bin is not None:
            path_entries = run_env.get("PATH", os.defpath).split(os.pathsep)
            if str(self.root) in path_entries:
                idx = path_entries.index(str(self.root)) + 1
                path_entries.insert(idx, str(self.shim_bin))
            else:
                path_entries.insert(0, str(self.shim_bin))
            run_env["PATH"] = os.pathsep.join(path_entries)
        result = subprocess.run(["sh", "-s"], input="export HOOK_PID=$$\n" + shims + body,
                                env=run_env,
                                text=True, capture_output=True, timeout=5)
        self.assertEqual(result.returncode, status, result.stderr)

    def test_only_adds_directory_search_permission_and_restores_read_only(self):
        self.run_hook()
        self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o751)
        self.assertEqual(stat.S_IMODE((self.xbin / "magisk").stat().st_mode), 0o755)
        self.run_hook()
        self.assertEqual(self.calls.read_text().splitlines(),
                         ["remount,bind,rw,relatime 750", "remount,bind,ro,relatime 751"])
        self.assertEqual(self.mounts.read_text(), self.mountinfo)

    def test_missing_su_leaves_directory_alone(self):
        (self.xbin / "su").unlink()
        self.run_hook()
        self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o750)
        self.assertFalse(self.calls.exists())
        self.assertEqual(self.appops.read_text().splitlines(),
                         ["appops set --user 0 dev.applewatchandroid.bridge MANAGE_ONGOING_CALLS allow"])

    def test_unrelated_or_ambiguous_mount_is_never_remounted(self):
        for data in (self.mountinfo.replace("tmpfs magisk", "ext4 /dev/block/system"),
                     self.mountinfo.replace("rw,seclabel", "ro,seclabel"),
                     self.mountinfo.replace("ro,relatime", "ro,nosuid,relatime"),
                     self.mountinfo + self.mountinfo.splitlines(keepends=True)[0]):
            with self.subTest(data=data):
                self.mounts.write_text(data)
                self.run_hook()
                self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o750)
                self.assertFalse(self.calls.exists())

    def test_failed_remount_does_not_change_permissions(self):
        self.run_hook(status=1, FAIL_MOUNT="remount,bind,rw,relatime")
        self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o750)
        self.assertEqual(self.calls.read_text().splitlines(), ["remount,bind,rw,relatime 750"])
        self.assertEqual(self.mounts.read_text(), self.mountinfo)

    def test_failed_chmod_still_restores_read_only(self):
        chmod = self.root / "chmod"
        chmod.write_text("#!/bin/sh\nexit 1\n")
        chmod.chmod(0o755)
        self.run_hook(status=1, PATH=os.pathsep.join((str(self.root), os.defpath)))
        self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o750)
        self.assertEqual(self.calls.read_text().splitlines(),
                         ["remount,bind,rw,relatime 750", "remount,bind,ro,relatime 750"])
        self.assertEqual(self.mounts.read_text(), self.mountinfo)

    def test_term_immediately_after_writable_remount_still_restores_read_only(self):
        self.run_hook(status=143, INTERRUPT="1")
        self.assertEqual(stat.S_IMODE(self.xbin.stat().st_mode), 0o750)
        self.assertEqual(self.calls.read_text().splitlines(),
                         ["remount,bind,rw,relatime 750", "remount,bind,ro,relatime 750"])
        self.assertEqual(self.mounts.read_text(), self.mountinfo)


if __name__ == "__main__":
    unittest.main()
