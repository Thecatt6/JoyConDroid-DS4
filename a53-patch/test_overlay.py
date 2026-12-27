#!/usr/bin/env python3
"""Run the real boot/repair scripts against real bind mounts and namespaces.

A private user+mount namespace stands in for the phone: separate "init", zygote
and Bluetooth processes with their own mount namespaces, plus fake Android
commands that track the radio state. No root, Android or firmware is needed.
JCD_TEST_SHELL selects the shell ("busybox sh", mksh...); JCD_COMPANION_SCRIPT
can point to a real post-fs-data.sh (original or fixed) instead of the stand-in.
"""
import hashlib, os, re, shutil, signal, subprocess, sys, tempfile, time, unittest, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
NSENTER = "/usr/bin/nsenter"  # test scaffolding; the scripts use the one in PATH
SHELL = os.environ.get("JCD_TEST_SHELL", "/bin/sh").split()
ORIG, PATCH, SHIM = b"original library", b"v4 patched library", b"companion shim"
JNI, REAL = "libbluetooth_jni.so", "libbluetooth_jni_orig.so"
FINGERPRINT = "samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys"
sha = lambda b: hashlib.sha256(b).hexdigest()

# Same copy loop, in-place overwrite and unconditional bind as Companion 1.2.1.
COMPANION = f"""#!/bin/sh
mkdir -p /dev/btlib64
for f in /apex/com.android.bt/lib64/*; do cp "$f" "/dev/btlib64/$(basename "$f")"; done
cp /apex/com.android.bt/lib64/{JNI} /dev/btlib64/{REAL}
cp "${{0%/*}}/libbluetooth_jni_shim.so" /dev/btlib64/{JNI}
mount --bind /dev/btlib64 /apex/com.android.bt/lib64
"""
# Maps the library like the linker does; dies if the shim replaced the original.
BLUETOOTH = """
import mmap, sys, time
f = open(sys.argv[1], "rb"); data = f.read()
if data not in (%r, %r): sys.exit(1)
m = mmap.mmap(f.fileno(), 0, prot=mmap.PROT_READ); open(sys.argv[2], "w").write("up")
time.sleep(600)
""" % (ORIG, PATCH)


@unittest.skipUnless(os.environ.get("JCD_IN_NS"), "needs unprivileged user namespaces")
class OverlayTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.procs = []
        self.addCleanup(self.kill_all)
        for d in ("dev", "apex", "bin", "companion", "ds4", "state"): (self.root / d).mkdir()
        self.dev, self.apex, self.state = self.root / "dev", self.root / "apex", self.root / "state"
        self.ds4, self.companion = self.root / "ds4", self.root / "companion"
        (self.apex / JNI).write_bytes(ORIG)
        (self.apex / "libother.so").write_bytes(b"other")
        self.overlay = self.dev / "btlib64"
        (self.companion / "module.prop").write_text("version=1.2.1\n")
        (self.companion / "libbluetooth_jni_shim.so").write_bytes(SHIM)
        self.script(self.companion / "patch_sym", "")
        real = os.environ.get("JCD_COMPANION_SCRIPT")
        text = Path(real).read_text() if real else COMPANION
        text = text.replace("14229840", str(len(ORIG)))
        self.script(self.companion / "post-fs-data.sh", self.paths(text), raw=True)
        (self.ds4 / "payload.so").write_bytes(PATCH)
        for f in (HERE / "module").glob("*.sh"):
            self.script(self.ds4 / f.name, self.paths(f.read_text()), raw=True)
        (self.root / "bt.py").write_text(BLUETOOTH)
        self.set(boot=1, radio=1, scan=1, log="", zygote="", bt="")
        self.init = self.spawn(["unshare", "-m", "--propagation", "private", "sleep", "600"])
        main = self.ds4 / "jcd-overlay.sh"
        main.write_text(main.read_text().replace("INIT=1\n", f"INIT={self.init.pid}\n"))
        self.commands()

    def paths(self, text):
        for old, new in ((ORIG_HASH, sha(ORIG)), (PATCH_HASH, sha(PATCH)),
                         ("/apex/com.android.bt/lib64", str(self.apex)),
                         ("/data/adb/modules/JoyConDroidCompanion", str(self.companion)),
                         ("/dev/btlib64", str(self.dev / "btlib64")), ("/dev/.jcd-", str(self.dev / ".jcd-")),
                         ("/dev/btaddr", str(self.dev / "btaddr")), ("/dev/btlinkmode", str(self.dev / "btlinkmode")),
                         ("/proc/1/", "/proc/self/"), ("chown bluetooth:bluetooth", "true")):
            text = text.replace(old, new)
        return text

    def script(self, path, body, raw=False):
        path.write_text(body if raw else "#!/bin/sh\n" + body)
        path.chmod(0o755)

    def commands(self):
        s, b = self.state, self.root / "bin"
        start = (f"python3 {self.root}/bt.py {self.apex}/{REAL} {s}/up >/dev/null 2>&1 & "
                 f"echo $! >{s}/bt; for i in 1 2 3 4 5 6 7 8 9 10; do [ -e {s}/up ] && break; "
                 f"kill -0 $! 2>/dev/null || break; command sleep 0.1; done")
        # The scripts start each other with "sh": it must be the shell under test too.
        self.script(b / "sh", f'exec {" ".join(SHELL)} "$@"\n')
        self.script(b / "start-bt", f"rm -f {s}/up\n{start}\n")
        self.script(b / "getprop", f'case "$1" in *fingerprint) echo "{FINGERPRINT}";; *) cat {s}/boot;; esac\n')
        self.script(b / "pidof", f'''for n; do case "$n" in zygote64) p=$(cat {s}/zygote);;
 com.android.bluetooth) p=$(cat {s}/bt);; *) p=;; esac
 [ -n "$p" ] && kill -0 $p 2>/dev/null && r="$r $p"; done; [ -n "$r" ] && echo $r\n''')
        self.script(b / "am", f'echo "am" >>{s}/log; kill $(cat {s}/bt) 2>/dev/null; echo >{s}/bt\n')
        self.script(b / "svc", f'''echo "svc $2" >>{s}/log; [ ! -e {s}/svc-fails ] || exit 1
case "$2" in disable) echo 0 >{s}/radio;; enable) echo 1 >{s}/radio
 {NSENTER} -t $(cat {s}/zygote) -m unshare -m --propagation private {b}/start-bt;; esac\n''')
        self.script(b / "cmd", f'''want=${{2#wait-for-state:}}; up=0
p=$(cat {s}/bt); [ -n "$p" ] && kill -0 $p 2>/dev/null && [ "$(cat {s}/radio)" = 1 ] && up=1
case "$want" in STATE_ON) [ $up = 1 ] && [ ! -e {s}/on-fails ];; *) [ $up = 0 ];; esac\n''')
        self.script(b / "settings", f'''k=$3; case "$k" in bluetooth_on) f={s}/radio;; *) f={s}/scan;; esac
case "$1" in get) cat $f;; put) echo "$4" >$f;; delete) echo null >$f;; esac\n''')
        for name in ("chcon", "log", "chown"): self.script(b / name, "exit 0\n")
        self.script(b / "sleep", "exec /bin/sleep 0.05\n")
        self.env = dict(os.environ, PATH=f"{b}:{os.environ['PATH']}")

    # --- phone model
    def set(self, **values):
        for k, v in values.items(): (self.state / k).write_text(f"{v}\n" if v != "" else "")
    def get(self, key): return (self.state / key).read_text().strip()
    def spawn(self, cmd):
        p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        self.procs.append(p)
        own = os.readlink("/proc/self/ns/mnt")
        for _ in range(200):
            try:
                if os.readlink(f"/proc/{p.pid}/ns/mnt") != own and b"sleep" in Path(f"/proc/{p.pid}/cmdline").read_bytes(): break
            except OSError: pass
            time.sleep(.01)
        return p
    def kill_all(self):
        try: os.kill(int(self.get("bt")), signal.SIGKILL)
        except (ValueError, OSError): pass
        for p in self.procs: p.kill(); p.wait()
    def in_ns(self, pid, *cmd, **kw):
        return subprocess.run([NSENTER, "-t", str(pid), "-m", *map(str, cmd)], env=self.env,
                              capture_output=True, text=True, **kw)
    def zygote_start(self):
        # Android's zygote is a slave of init's namespace; /apex itself is private.
        z = self.spawn([NSENTER, "-t", str(self.init.pid), "-m", "unshare", "-m",
                        "--propagation", "private", "sleep", "600"])
        self.set(zygote=z.pid, boot=1)
        if self.get("radio") == "1": self.bluetooth_start()
    def bluetooth_start(self):
        self.in_ns(self.get("zygote"), "unshare", "-m", "--propagation", "private", self.root / "bin/start-bt")
    def zygote_stop(self):
        self.set(boot=0)
        for k in ("bt", "zygote"):
            try: os.kill(int(self.get(k)), signal.SIGKILL)
            except (ValueError, OSError): pass
        for p in self.procs[1:]: p.wait()
        self.set(bt="", zygote="")
    def companion_run(self): return self.in_ns(self.init.pid, "sh", self.companion / "post-fs-data.sh")
    def run_module(self, name, *args, ns=None, wait=True):
        cmd = [NSENTER, "-t", str(ns or self.init.pid), "-m", "sh", str(self.ds4 / name), *args]
        if not wait: return subprocess.Popen(cmd, env=self.env, stdout=subprocess.PIPE, text=True)
        return subprocess.run(cmd, env=self.env, capture_output=True, text=True, timeout=60)
    def boot(self):
        """KernelSU order: post-fs-data, post-mount, zygote, service."""
        self.companion_run()
        self.run_module("post-mount.sh")
        self.zygote_start()
        return self.run_module("service.sh")
    @property
    def log(self): return (self.ds4 / "last-boot.log").read_text()
    @property
    def radio_log(self): return self.get("log")
    def mounts(self):
        return Path(f"/proc/{self.init.pid}/mountinfo").read_text().count(f" {self.apex} ")
    def assertActive(self):
        self.assertEqual((self.overlay / REAL).read_bytes(), PATCH, self.log)
        self.assertEqual((self.overlay / JNI).read_bytes(), SHIM)
        maps = Path(f"/proc/{self.get('bt')}/maps").read_text()
        line = next(l for l in maps.splitlines() if REAL in l)
        self.assertNotIn("deleted", line, self.log)
        self.assertEqual(int(line.split()[4]), (self.overlay / REAL).stat().st_ino)
        self.assertEqual((self.get("radio"), self.get("scan")), ("1", "1"))
        self.assertFalse((self.ds4 / "pending").exists())
        self.assertFalse((self.dev / ".jcd-ds4-lock").exists())

    # --- scenarios
    def test_boot_applies_before_bluetooth_starts(self):
        self.assertEqual(self.boot().returncode, 0, self.log)
        self.assertActive()
        self.assertEqual(self.radio_log, "")
        self.assertIn("Patch ready before Bluetooth starts", self.log)

    def test_repeated_soft_reboots(self):
        self.boot()
        for _ in range(3):
            self.zygote_stop()
            self.assertEqual(self.boot().returncode, 0, self.log)
            self.assertActive()
        self.assertEqual(self.radio_log, "")

    def test_without_early_stage_only_bluetooth_restarts(self):
        # Manager without post-mount, or module installed on a running system.
        self.companion_run(); self.zygote_start()
        self.assertEqual(self.run_module("service.sh").returncode, 0, self.log)
        self.assertActive()
        self.assertEqual(self.radio_log.split("\n"), ["svc disable", "am", "svc enable"])

    def test_broken_overlay_is_repaired_without_reboot(self):
        # The state behind "Companion mount or shim invalid": two binds, original lost.
        self.companion_run(); self.companion_run(); self.zygote_start()
        r = self.run_module("action.sh")
        self.assertEqual(r.returncode, 0, r.stdout + self.log)
        self.assertIn("library=v4 patch", r.stdout)
        self.assertIn("loaded by Bluetooth=yes", r.stdout)
        self.assertActive()

    def test_root_loaded_after_boot(self):
        # post-fs-data was skipped, so nothing is mounted while Bluetooth runs.
        self.set(radio=0); self.zygote_start(); self.set(radio=1)
        self.run_module("post-mount.sh")
        self.assertIn("left to the boot stage", self.log)
        self.assertFalse(self.overlay.exists())
        self.assertEqual(self.run_module("service.sh").returncode, 0, self.log)
        self.assertActive()
        self.assertEqual(self.mounts(), 1)

    def test_repair_from_an_app_namespace(self):
        self.companion_run(); self.zygote_start()
        app = self.spawn([NSENTER, "-t", self.get("zygote"), "-m", "unshare", "-m",
                          "--propagation", "private", "sleep", "600"])
        r = self.run_module("jcd-overlay.sh", "repair", ns=app.pid)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertActive()

    def test_two_instances_take_turns(self):
        self.companion_run(); self.zygote_start()
        both = [self.run_module("service.sh", wait=False) for _ in range(2)]
        self.assertEqual([p.wait(60) for p in both], [0, 0], self.log)
        [p.stdout.close() for p in both]
        self.assertActive()
        self.assertEqual(self.radio_log.count("svc disable"), 1)

    def test_killed_attempt_is_recovered(self):
        self.companion_run(); self.zygote_start()
        lock = self.dev / ".jcd-ds4-lock"
        lock.mkdir(); (lock / "owner").write_text("999999 1\n")
        (self.ds4 / "pending").write_text("tries=1\nscan=1\n")
        self.set(scan=0)
        self.assertEqual(self.run_module("service.sh").returncode, 0, self.log)
        self.assertActive()

    def test_failure_restores_original_and_stops_after_three_attempts(self):
        self.companion_run(); self.zygote_start()
        (self.state / "on-fails").touch()
        for _ in range(3):
            self.assertNotEqual(self.run_module("service.sh").returncode, 0)
            self.assertEqual((self.overlay / REAL).read_bytes(), ORIG, self.log)
            self.assertEqual((self.get("radio"), self.get("scan")), ("1", "1"))
        before = self.radio_log
        self.assertNotEqual(self.run_module("service.sh").returncode, 0)
        self.assertEqual(self.radio_log, before)
        self.assertIn("automatic retry stopped", self.log)
        (self.state / "on-fails").unlink()
        self.assertEqual(self.run_module("action.sh").returncode, 0, self.log)
        self.assertActive()

    def test_bluetooth_off_stays_off(self):
        self.companion_run(); self.set(radio=0); self.zygote_start()
        self.assertEqual(self.run_module("service.sh").returncode, 0, self.log)
        self.assertEqual(self.get("radio"), "0")
        self.assertEqual((self.overlay / REAL).read_bytes(), PATCH)
        self.assertNotIn("svc enable", self.radio_log)

    def test_refuses_foreign_overlay_and_other_firmware(self):
        other = self.root / "other"; other.mkdir(); (other / JNI).write_bytes(b"other module")
        self.in_ns(self.init.pid, "mount", "--bind", other, self.apex)
        self.zygote_start()
        self.assertNotEqual(self.run_module("service.sh").returncode, 0)
        self.assertIn("Another module covers", self.log)
        self.script(self.root / "bin/getprop", "echo other/firmware\n")
        self.run_module("post-mount.sh")
        self.assertIn("Firmware mismatch", self.log)
        self.assertEqual(self.radio_log, "")
        self.assertEqual((other / JNI).read_bytes(), b"other module")

    def test_status_changes_nothing(self):
        self.companion_run(); self.companion_run(); self.zygote_start()
        r = self.run_module("jcd-overlay.sh", "status")
        self.assertIn("library=OVERWRITTEN" if self.mounts() == 2 else "library=original", r.stdout)
        self.assertEqual(self.radio_log, "")
        self.assertFalse((self.ds4 / "last-boot.log").exists())


class InstallerTest(unittest.TestCase):
    """customize.sh with KernelSU's helpers stubbed, from the real update ZIP."""
    def install(self, installed):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp); new, old = tmp / "new", tmp / "old"
            subprocess.run([sys.executable, HERE / "build-module.py", "--update", tmp / "u.zip"], check=True, capture_output=True)
            with zipfile.ZipFile(tmp / "u.zip") as z:
                self.assertNotIn("payload.so", z.namelist())
                z.extractall(new)
            old.mkdir()
            if installed is not None: (old / "payload.so").write_bytes(installed)
            text = (new / "customize.sh").read_text().replace(PATCH_HASH, sha(PATCH)) \
                .replace("/data/adb/modules/jcd_ds4_dual_role_a53", str(old))
            helpers = (f"MODPATH={new}\ngetprop() {{ echo '{FINGERPRINT}'; }}\nui_print() {{ echo \"$1\"; }}\n"
                       "abort() { echo \"ABORT $1\"; exit 1; }\nset_perm() { [ -f \"$1\" ] && chmod $4 \"$1\" || abort \"no $1\"; }\n")
            r = subprocess.run([*SHELL, "-c", helpers + text + '\necho "hot=$MODULE_HOT_RUN_SCRIPT"'], capture_output=True, text=True)
            return r, (new / "payload.so").exists() and (new / "payload.so").read_bytes()
    def test_update_reuses_installed_library(self):
        r, payload = self.install(PATCH)
        self.assertEqual((r.returncode, payload), (0, PATCH), r.stdout + r.stderr)
        self.assertIn("hot=action.sh", r.stdout)
    def test_update_refuses_missing_or_wrong_library(self):
        self.assertIn("ABORT Update only", self.install(None)[0].stdout)
        self.assertIn("ABORT Wrong locally", self.install(ORIG)[0].stdout)


main = (HERE / "module/jcd-overlay.sh").read_text()
ORIG_HASH, PATCH_HASH = (re.search(rf"^{n}=(\w+)$", main, re.M)[1] for n in ("ORIG", "PATCH"))

if __name__ == "__main__":
    if not os.environ.get("JCD_IN_NS"):
        ns = ["unshare", "-rm", "--propagation", "private"]
        if subprocess.run([*ns, "true"], capture_output=True).returncode == 0:
            os.execvpe(ns[0], [*ns, sys.executable, *sys.argv], dict(os.environ, JCD_IN_NS="1"))
    unittest.main()
