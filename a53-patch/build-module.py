#!/usr/bin/env python3
"""Generate a local-only module ZIP from the exact original extracted library."""
import argparse, pathlib, tempfile, zipfile, stat
from patch_dual_role import make_patch, sha
HERE=pathlib.Path(__file__).resolve().parent
EXPECTED="80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491"
p=argparse.ArgumentParser(description=__doc__)
p.add_argument("original",type=pathlib.Path)
p.add_argument("output",type=pathlib.Path)
a=p.parse_args()
data,_,_=make_patch(a.original.read_bytes(),"dynamic")
if sha(data)!=EXPECTED:raise SystemExit("Unexpected patched hash; refusing module")
with a.output.open("xb") as out:
    with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED) as z:
        for path in sorted((HERE/"module").iterdir()):
            i=zipfile.ZipInfo(path.name)
            i.create_system=3
            i.external_attr=(stat.S_IFREG | (0o755 if path.suffix==".sh" else 0o644))<<16
            i.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(i,path.read_bytes())
        i=zipfile.ZipInfo("payload.so");i.create_system=3;i.external_attr=(stat.S_IFREG|0o600)<<16;i.compress_type=zipfile.ZIP_DEFLATED
        z.writestr(i,data)
print("Created LOCAL-ONLY module:",a.output)
print("Do not redistribute the embedded firmware binary.")
