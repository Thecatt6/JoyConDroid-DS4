#!/usr/bin/env python3
"""Build a firmware-specific, one-boot HID Host + HID Device experiment."""
import argparse
import hashlib
import pathlib
import re
import struct
import subprocess
import tempfile
import json

HERE = pathlib.Path(__file__).resolve().parent
ORIGINAL_SHA = "ca61f2dc3d3071a34ed2375cf19a1ba53a48dc67594c090f6dec05e354766100"
FINGERPRINT = "samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys"
CAVE = 0xce70c0  # after RX end and the TLS NOBITS virtual range; zero-filled file padding
CAVE_END = 0xce8000
# Eighth argument (security level) of registration and third security argument
# of outgoing ConnectReqWithSecurity are untouched.
ALIASES = {0x11: 0xf011, 0x13: 0xf013}
HD_PSM_SITES = {
    0x91fe44: 0x11,  # hidd_conn_reg: register ctl
    0x91feb0: 0x13,  # register intr
    0x91fee4: 0x11,  # rollback ctl if intr failed
    0x920018: 0x11,  # hidd_conn_dereg: ctl
    0x920034: 0x13,  # dereg intr
    0x9201d0: 0x11,  # hidd_conn_initiate: connect ctl
    0x921358: 0x13,  # hidd_l2cif_config_cfm: connect intr
}
EXTERNALS = {
    "register_resume": 0x9261c4,
    "lookup_rcb": 0x948a5c,
    "hd_reg_flag": 0xdf7254,
    "hd_peer": 0xdf7171,
    "connect_resume": 0x926b6c,
    "sec_reg_resume": 0x8d3b08,
    "sec_access_resume": 0x8d7770,
}

def sha(data):
    return hashlib.sha256(data).hexdigest()

def branch(src, dst, link=False):
    offset = dst - src
    if offset % 4 or not -(1<<27) <= offset < (1<<27):
        raise ValueError(f"unencodable branch {src:#x} => {dst:#x}")
    return (0x94000000 if link else 0x14000000) | ((offset//4) & 0x3ffffff)

def mov_w1(value):
    return 0x52800001 | (value << 5)

def parse_mac(value):
    if value.lower() == "dynamic":
        return "dynamic"
    if value.lower() == "none":
        return None
    if not re.fullmatch(r"[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}", value):
        raise ValueError("Receiver must be a Bluetooth MAC (AA:BB:CC:DD:EE:FF), dynamic or none")
    raw = bytes.fromhex(value.replace(":", ""))
    if raw in (bytes(6), bytes([255])*6):
        raise ValueError("Invalid receiver MAC")
    return raw

def assemble(receiver):
    dynamic = receiver == "dynamic"
    mac = bytes(6) if dynamic else receiver or bytes(6)
    values = {"HAS_RECEIVER": int(receiver is not None and not dynamic),
              "DYNAMIC_RECEIVER": int(dynamic),
              "MAC_LO": int.from_bytes(mac[:2],"little"),
              "MAC_MID": int.from_bytes(mac[2:4],"little"),
              "MAC_HI": int.from_bytes(mac[4:],"little")}
    with tempfile.TemporaryDirectory(prefix="jcd-v3-") as tmp:
        tmp = pathlib.Path(tmp)
        # Definitions before the source permit LLVM's integrated assembler .if.
        source = tmp/"dual.S"
        source.write_text("".join(f".equ {k},{v}\n" for k,v in values.items()) +
                          (HERE/"dual_role.S").read_text())
        obj, elf, payload = [tmp/n for n in ("dual.o","dual.elf","dual.bin")]
        subprocess.run(["llvm-mc","-triple=aarch64","-filetype=obj",str(source),"-o",str(obj)],check=True)
        subprocess.run(["ld.lld","-m","aarch64elf",f"-Ttext={CAVE:#x}","-e","store_wire_psm",
                        *[f"--defsym={k}={v:#x}" for k,v in EXTERNALS.items()],
                        str(obj),"-o",str(elf)],check=True)
        subprocess.run(["llvm-objcopy","--only-section=.text","-O","binary",str(elf),str(payload)],check=True)
        result = payload.read_bytes()
        sym = {}
        for line in subprocess.check_output(["llvm-nm","--defined-only",str(elf)],text=True).splitlines():
            a,_,name = line.split(maxsplit=2)
            sym[name] = int(a,16)
        # Linker output is small; preserve disassembly for inspection.
        dis = subprocess.check_output(["llvm-objdump","-d",str(elf)],text=True)
        if not result or len(result)%4 or CAVE+len(result)>CAVE_END:
            raise ValueError("Payload does not fit RX padding")
        if "Thunk" in dis or "veneer" in dis:
            raise ValueError("Unexpected linker thunk")
        return result, sym, dis

def make_patch(original, receiver):
    if sha(original) != ORIGINAL_SHA:
        raise ValueError("Wrong firmware/original SHA-256; no patch made")
    data = bytearray(original)
    payload, sym, dis = assemble(receiver)
    patches = {
        # Start HD directly, without BTA_HhDisable and without synthetic HH teardown.
        0x61f65c: (0x9400b1e2, branch(0x61f65c,0x61f044,True)),
        # HD disabled/unregistered: HH already alive; do not re-initialize it.
        0x62099c: (0x9400ad12, 0xd503201f),
        # HIDD receives an internal PSM from L2CAP callback; normalize just the callback.
        0x9209f0: (0x2a0203f5, 0x12001c55),  # and w21,w2,#0xff
        # Alias real_psm normalization; original field write retained in thunk.
        0x9261c0: (0x79000ab3, branch(0x9261c0,sym["store_wire_psm"])),
        # Classic incoming lookup receives remote LCB via x19.
        0x942b8c: (0x940017b4, branch(0x942b8c,sym["route_incoming"],True)),
        0x926b68: (0xf800865e, branch(0x926b68,sym["guard_outgoing"])),
        # Both security routines receive the original on-wire PSM.
        0x8d3b04: (0x2a0003e8, branch(0x8d3b04,sym["real_security_registration"])),
        0x8d776c: (0xf800865e, branch(0x8d776c,sym["real_security_access"])),
    }
    for off,psm in HD_PSM_SITES.items():
        patches[off] = (mov_w1(psm),mov_w1(ALIASES[psm]))
    for off,(old,new) in patches.items():
        actual, = struct.unpack_from("<I",data,off)
        if actual != old:
            raise ValueError(f"Unexpected instruction {off:#x}: {actual:#x} != {old:#x}")
        struct.pack_into("<I",data,off,new)

    # Extend ONLY original RX PT_LOAD within its already allocated 4K page.
    # No extra segment, no writable/executable mapping, no partition changes.
    phoff, = struct.unpack_from("<Q",data,32)
    phentsize, phnum = struct.unpack_from("<HH",data,54)
    if phentsize != 56 or phnum != 11:
        raise ValueError("ELF program headers changed")
    rx = None
    for i in range(phnum):
        off = phoff+i*phentsize
        typ,flags,fo,va,pa,fs,ms,align = struct.unpack_from("<IIQQQQQQ",data,off)
        if typ == 1 and flags == 5:
            if rx is not None or (fo,va,pa,fs,ms,align) != (0x2e7000,0x2e7000,0x2e7000,0xa00090,0xa00090,0x1000):
                raise ValueError("Unexpected RX segment")
            rx = off
        if typ == 1 and flags & 2 and flags & 1:
            raise ValueError("Unexpected existing RWX segment")
    if rx is None or any(original[0xce7090:CAVE_END]):
        raise ValueError("RX padding not empty or segment absent")
    end = CAVE+len(payload)
    struct.pack_into("<QQ",data,rx+32,end-0x2e7000,end-0x2e7000)
    data[CAVE:end] = payload
    # Ensure no other byte differs.
    allowed = set(range(rx+32,rx+48)) | set(range(CAVE,end))
    for off in patches:
        allowed.update(range(off,off+4))
    if len(data)!=len(original) or any(a!=b and i not in allowed for i,(a,b) in enumerate(zip(original,data))):
        raise ValueError("Modification outside approved regions")
    return bytes(data), dis, patches

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original",type=pathlib.Path)
    parser.add_argument("output",type=pathlib.Path)
    parser.add_argument("--receiver",required=True,
                        help="Exact remote Bluetooth address, dynamic for native HIDD peer routing (v4), or none for isolated DS4 test")
    parser.add_argument("--verify",action="store_true",help="Rebuild and compare existing output without writing")
    a=parser.parse_args()
    receiver=parse_mac(a.receiver)
    if a.original.resolve()==a.output.resolve():
        parser.error("Will not overwrite original")
    result,dis,patches=make_patch(a.original.read_bytes(),receiver)
    manifest={"version":4 if receiver == "dynamic" else 3,"fingerprint":FINGERPRINT,"original_sha256":ORIGINAL_SHA,
              "patched_sha256":sha(result),"receiver":"dynamic" if receiver == "dynamic" else a.receiver.upper() if receiver else "none"}
    if a.verify:
        if result!=a.output.read_bytes():
            raise SystemExit("Verification failed: not the reproducible patch binary")
        print("Verified",sha(result))
        return
    # Never overwrite existing files.
    with a.output.open("xb") as f: f.write(result)
    with a.output.with_suffix(".json").open("x") as f: json.dump(manifest,f,indent=2);f.write("\n")
    with a.output.with_suffix(".disasm.txt").open("x") as f:
        f.write(dis+"\nHooks (file offset, original, patched):\n")
        for off,(old,new) in sorted(patches.items()):
            f.write(f"{off:08x} {old:08x} -> {new:08x}\n")
    print("Created",a.output,"sha256",sha(result),"receiver",manifest["receiver"])

if __name__=="__main__":
    main()
