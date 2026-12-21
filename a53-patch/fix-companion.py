#!/usr/bin/env python3
"""Generate a local script for the exact Companion 1.2.1 / A53 firmware."""
import argparse
import hashlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
EXPECTED = "3c21df1215f7f672a4354e1cfea81fec851e1265d3a1fa9c5e34b7ff3280aac7"
FINGERPRINT = "samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys"
HOOK = 'setup_overlay() {\n'
MARK = "# A53-only overlay implementation injected into Companion 1.2.1."

def generate(raw: bytes) -> bytes:
    # Normalize Windows text transfer only; still require the exact contents.
    raw = raw.replace(b"\r\n", b"\n")
    if hashlib.sha256(raw).hexdigest() != EXPECTED:
        raise ValueError("Not the exact upstream Companion 1.2.1 post-fs-data.sh; refusing")
    src = raw.decode("utf-8")
    if src.count(HOOK) != 1:
        raise ValueError("Unexpected setup_overlay definition")
    helper = (HERE / "companion-a53-overlay.sh").read_text()
    guard = f'''{HOOK}    if [ "$1" = /apex/com.android.bt/lib64 ] && [ "$(getprop ro.build.fingerprint)" = '{FINGERPRINT}' ]; then
        jcd_a53_overlay "$@"
        return $?
    fi
'''
    return src.replace(HOOK, helper + "\n" + guard, 1).encode()

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("original", type=Path)
    p.add_argument("output", type=Path)
    a = p.parse_args()
    try:
        output = generate(a.original.read_bytes())
        with a.output.open("xb") as f:
            f.write(output)
    except (OSError, ValueError) as e:
        p.exit(1, f"{e}\n")
    print("Generated locally:", a.output)
    print("Install only on the matching A53 after backing up the original script; full reboot required.")
