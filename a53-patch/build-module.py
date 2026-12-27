#!/usr/bin/env python3
"""Generate a local-only module ZIP from the exact original extracted library.

With --update the ZIP carries only the scripts: the installer reuses the patched
library of the module already on the phone. It needs no LLVM tools and contains
no firmware, so it is safe to share.
"""
import argparse, pathlib, stat, zipfile
HERE=pathlib.Path(__file__).resolve().parent
EXPECTED="80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491"
p=argparse.ArgumentParser(description=__doc__,formatter_class=argparse.RawDescriptionHelpFormatter)
p.add_argument("--update",action="store_true",help="scripts only, without the library")
p.add_argument("paths",type=pathlib.Path,nargs="+",metavar="[ORIGINAL] OUTPUT")
a=p.parse_args()
if len(a.paths)!=(1 if a.update else 2):p.error("expected OUTPUT with --update, otherwise ORIGINAL OUTPUT")
data=None
if not a.update:
    from patch_dual_role import make_patch, sha
    data,_,_=make_patch(a.paths[0].read_bytes(),"dynamic")
    if sha(data)!=EXPECTED:raise SystemExit("Unexpected patched hash; refusing module")
output=a.paths[-1]
with output.open("xb") as out:
    with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED) as z:
        for path in sorted((HERE/"module").iterdir()):
            i=zipfile.ZipInfo(path.name)
            i.create_system=3
            i.external_attr=(stat.S_IFREG | (0o755 if path.suffix==".sh" else 0o644))<<16
            i.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(i,path.read_bytes())
        if data is not None:
            i=zipfile.ZipInfo("payload.so");i.create_system=3;i.external_attr=(stat.S_IFREG|0o600)<<16;i.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(i,data)
if data is None:print("Created update module (no firmware inside):",output)
else:
    print("Created LOCAL-ONLY module:",output)
    print("Do not redistribute the embedded firmware binary.")
