#!/usr/bin/env python3
"""Exercise real shell branching against simulated mount identities/hashes.
No mounts, root, Android services or firmware are used.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
STOCK = 'ca61f2dc3d3071a34ed2375cf19a1ba53a48dc67594c090f6dec05e354766100'
PATCH = '80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491'
SHIM = 'a' * 64
NAME = 'libbluetooth_jni.so'
ORIGINAL = 'libbluetooth_jni_orig.so'

class OverlayTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.dev = self.root / 'dev'
        self.dev.mkdir()
        self.lib = self.root / 'apex'
        self.lib.mkdir()
        self.mod = self.root / 'module'
        self.mod.mkdir()
        (self.mod / 'libbluetooth_jni_shim.so').write_text(SHIM)
        (self.mod / 'patch_sym').write_text('#!/bin/sh\nprintf "%s" "$MOCK_STOCK" > "$1"\n')
        (self.mod / 'patch_sym').chmod(0o755)
        (self.lib / NAME).write_bytes(b'V' * 14229840)
        (self.lib / 'other.so').write_text('other')
        self.counter = self.root / 'mounts'
        self.initcounter = self.root / 'initmounts'
        self.counter.write_text('0')
        self.initcounter.write_text('0')
        self.overlay = self.dev / 'btlib64'
        self.mountlog = self.root / 'mountlog'
        self.mountlog.write_text('')
        self.env = dict(os.environ, MOCK_STOCK=STOCK)
        helper = (HERE / 'companion-a53-overlay.sh').read_text()
        helper = helper.replace('/proc/1/root$lib', '$lib').replace('/dev/', str(self.dev) + '/')
        # mock kernel views, SELinux, and bind; preserve actual copy/stage
        # operations and directory identities using a symlink for the bind.
        mocks = f'''
MODDIR='{self.mod}'
jcd_hash() {{
    [ -f "$1" ] || return 1
    if [ "$(wc -c < "$1")" = 64 ]; then cat "$1"; else echo unpatched; fi
}}
jcd_mount_count() {{
    case "$1" in /proc/self/*) cat '{self.counter}';; /proc/1/*) cat '{self.initcounter}';; *) return 1;; esac
}}
jcd_identity() {{ stat -Lc '%d:%i' "$1"; }}
chcon() {{ return 0; }}
log() {{ return 0; }}
mount() {{
    echo bind >> '{self.mountlog}'
    mv "$3" "$3.stock" && ln -s "$2" "$3" &&
    echo 1 > '{self.counter}' && echo 1 > '{self.initcounter}'
}}
jcd_a53_overlay '{self.lib}' {NAME}
'''
        self.script = helper + '\n' + mocks
    def run_setup(self, ok=True):
        p = subprocess.run(['sh', '-c', self.script], env=self.env, capture_output=True, text=True)
        self.assertEqual(p.returncode == 0, ok, p.stderr)
        return p.stderr
    def test_cold_then_repeated_stock_and_patched(self):
        self.run_setup()
        self.assertEqual((self.overlay / ORIGINAL).read_text(), STOCK)
        self.assertEqual((self.overlay / 'other.so').read_text(), 'other')
        for _ in range(3):
            self.assertIn('Reusing', self.run_setup())
        (self.overlay / ORIGINAL).write_text(PATCH)
        for _ in range(3):
            self.assertIn('Reusing', self.run_setup())
            self.assertEqual((self.overlay / ORIGINAL).read_text(), PATCH)
        self.assertEqual(self.mountlog.read_text(), 'bind\n')
    def test_corruption_and_duplicate_fail_without_writes(self):
        self.run_setup()
        (self.overlay / ORIGINAL).write_text(SHIM)
        self.assertIn('Invalid original hash', self.run_setup(False))
        self.assertEqual((self.overlay / ORIGINAL).read_text(), SHIM)
        self.counter.write_text('2')
        self.initcounter.write_text('2')
        self.assertIn('Duplicate', self.run_setup(False))
        self.assertEqual(self.mountlog.read_text(), 'bind\n')
    def test_wrong_namespace(self):
        self.initcounter.write_text('1')
        self.assertIn('namespaces disagree', self.run_setup(False))
        self.assertFalse(self.overlay.exists())
    def test_orphan(self):
        self.overlay.mkdir()
        self.assertIn('Orphan', self.run_setup(False))
        self.assertEqual(self.mountlog.read_text(), '')
    def test_wrong_firmware_hash(self):
        self.env['MOCK_STOCK'] = 'b' * 64
        self.assertIn('SHA256 mismatch', self.run_setup(False))
        self.assertFalse(self.overlay.exists())
        self.assertEqual(self.mountlog.read_text(), '')
    def test_unexpected_shim(self):
        self.run_setup()
        (self.overlay / NAME).write_text('b' * 64)
        self.assertIn('Unexpected shim', self.run_setup(False))
        self.assertEqual(self.mountlog.read_text(), 'bind\n')

class ServiceReuseTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.dev = self.root / 'dev'
        self.dev.mkdir()
        self.overlay = self.dev / 'btlib64'
        self.overlay.mkdir()
        self.apex = self.root / 'apex'
        self.apex.symlink_to(self.overlay)
        self.companion = self.root / 'companion'
        self.companion.mkdir()
        (self.companion / 'module.prop').write_text('version=1.2.1\n')
        (self.companion / 'libbluetooth_jni_shim.so').write_text(SHIM)
        self.module = self.root / 'ds4'
        self.module.mkdir()
        (self.module / 'payload.so').write_text(PATCH)
        (self.overlay / NAME).write_text(SHIM)
        (self.overlay / ORIGINAL).write_text(PATCH)
        self.mounts = self.root / 'mountinfo'
        self.mounts.write_text(f'1 2 0:1 /btlib64 {self.apex} rw - tmpfs tmpfs rw\n')
        self.radio_log = self.root / 'radio'
        self.radio_log.write_text('')
        src = (HERE / 'module/service.sh').read_text()
        src = src.replace('/proc/1/root$APEX', '$APEX')
        src = src.replace('/apex/com.android.bt/lib64', str(self.apex))
        src = src.replace('/dev/btlib64', str(self.dev / 'btlib64')).replace('/dev/.jcd-', str(self.dev / '.jcd-'))
        src = src.replace('/proc/self/mountinfo', str(self.mounts)).replace('/proc/1/mountinfo', str(self.mounts))
        src = src.replace('/data/adb/modules/JoyConDroidCompanion', str(self.companion))
        src = src.replace('sha256sum "$1" 2>/dev/null | awk \'{print $1}\'', 'cat "$1" 2>/dev/null')
        mocks = f"""
getprop() {{
  case "$1" in ro.build.fingerprint) echo 'samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys';;
    sys.boot_completed) echo 1;; esac
}}
sleep() {{ :; }}
log() {{ :; }}
pidof() {{ :; }}
stat() {{ command stat -L "$@"; }}
svc() {{ echo svc >> '{self.radio_log}'; return 1; }}
settings() {{ echo settings >> '{self.radio_log}'; return 1; }}
"""
        self.script = self.module / 'service.sh'
        self.script.write_text(mocks + src)
    def run_service(self, ok=True):
        p = subprocess.run(['sh', str(self.script)], capture_output=True, text=True)
        log = (self.module / 'last-boot.log').read_text()
        self.assertEqual(p.returncode == 0, ok, log)
        self.assertEqual(self.radio_log.read_text(), '')
        return log
    def test_existing_patch_reused_no_radio_changes(self):
        for _ in range(3):
            self.assertIn('Existing verified v4 overlay reused', self.run_service())
        self.assertEqual((self.overlay / ORIGINAL).read_text(), PATCH)
        self.assertFalse((self.module / 'pending').exists())
    def test_invalid_or_duplicate_overlay_refused(self):
        (self.overlay / ORIGINAL).write_text(SHIM)
        self.assertIn('Unrecognized original library', self.run_service(False))
        self.mounts.write_text(self.mounts.read_text() * 2)
        self.assertIn('Companion mount or shim invalid', self.run_service(False))
    def test_pending_refused(self):
        (self.module / 'pending').touch()
        self.assertIn('Previous incomplete attempt', self.run_service(False))


if __name__ == '__main__':
    unittest.main(verbosity=2)
