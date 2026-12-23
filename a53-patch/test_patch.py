#!/usr/bin/env python3
"""Offline instruction-level routing check; does NOT emulate Samsung's full stack."""
from pathlib import Path
import os
import re
import struct
import unittest
from patch_dual_role import assemble, branch, make_patch, parse_mac, ALIASES, HERE, CAVE, EXTERNALS

class Machine:
    """Interpreter for the tiny trampoline instruction subset as decoded by llvm-objdump."""
    def __init__(self, dis, symbols):
        self.ins={}
        self.syms=symbols
        for line in dis.splitlines():
            m=re.match(r"\s*([0-9a-f]+):\s+[0-9a-f]{8}\s+(\S+)\s*(.*?)\s*(?://.*)?$",line)
            if not m: continue
            pc=int(m[1],16); op=m[2]; arg=m[3].split(" <")[0]
            self.ins[pc]=(op,[v.strip() for v in re.split(r",\s*(?![^\[]*\])",arg)] if arg else [])
    def run(self, entry, regs, mem=None):
        regs=regs.copy(); mem={} if mem is None else mem.copy()
        eq=False
        pc=self.syms[entry]
        def get(r):
            if r in ("xzr","wzr"): return 0
            return regs.get("x"+r[1:],0) & (0xffffffff if r[0]=="w" else 0xffffffffffffffff)
        def put(r,v):
            if r not in ("xzr","wzr"): regs["x"+r[1:]]=v & (0xffffffff if r[0]=="w" else 0xffffffffffffffff)
        def val(s):
            return int(s[1:],0) if s.startswith("#") else get(s)
        def addr(s):
            a=s.strip("[]").split(",")
            return get(a[0])+ (int(a[1].strip()[1:],0) if len(a)>1 else 0)
        def load(a,n):
            return sum(mem.get(a+i,0)<<(8*i) for i in range(n))
        def save(a,v,n):
            for i in range(n):mem[a+i]=(v>>(8*i))&255
        for steps in range(100):
            if pc not in self.ins: return pc,regs,mem
            op,a=self.ins[pc]; pc+=4
            if op=="mov": put(a[0],val(a[1]))
            elif op=="movk":
                shift=int(a[2].split("#")[1],0)
                put(a[0],(get(a[0])&~(0xffff<<shift)) | (val(a[1])<<shift))
            elif op=="cmp": eq=val(a[0])==val(a[1])
            elif op=="add": put(a[0],val(a[1])+val(a[2]))
            elif op=="and": put(a[0],val(a[1])&val(a[2]))
            elif op=="orr": put(a[0],val(a[1])|val(a[2]))
            elif op in ("b","b.eq","b.ne"):
                if op=="b" or (op=="b.eq" and eq) or (op=="b.ne" and not eq):pc=int(a[0],0)
            elif op=="tbz":
                if not (get(a[0]) & (1<<val(a[1]))): pc=int(a[2],0)
            elif op=="adrp": put(a[0],int(a[1],0))
            elif op in ("ldr","ldrh","ldrb"):
                put(a[0],load(addr(a[1]),{"ldr":4,"ldrh":2,"ldrb":1}[op]))
            elif op in ("str","strh"):
                save(addr(a[1]),get(a[0]),2 if op=="strh" else 8)
                if len(a)>2:put(a[1].strip("[]"),addr(a[1])+val(a[2]))
            elif op=="ret": return get("x30"),regs,mem
            else: raise AssertionError((pc,op,a))
        raise AssertionError("Unexpected loop")

class PatchTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mac=parse_mac("12:34:56:78:9A:BC")
        cls.original=Path(os.environ["JCD_ORIGINAL_SO"]).read_bytes() if os.environ.get("JCD_ORIGINAL_SO") else None
        _,s,d=assemble(None);cls.probe=Machine(d,s)
        _,s,d=assemble(cls.mac);cls.receiver=Machine(d,s)

    def test_patch_reproducibility(self):
        if self.original is None:self.skipTest("Set JCD_ORIGINAL_SO to the exact original for firmware hash tests")
        image,_,patches=make_patch(self.original,None)
        self.assertEqual(__import__("hashlib").sha256(image).hexdigest(),"424e3474737e8efbc1b2781f46bf8a656619f99531cc4d8ad6f2ccc685aa9975")
        self.assertEqual(len(patches),15)
        self.assertEqual(len(image),len(self.original))
        with self.assertRaises(ValueError): make_patch(b"bad firmware",None)

    def test_all_psms_trampoline_security_and_wire(self):
        # Exhaustive over full u16 PSM range; verify only two internal aliases change,
        # and all other argument registers + security level are preserved.
        m=self.receiver
        for psm in range(65536):
            real=psm&255 if psm in ALIASES.values() else psm
            pc,r,mem=m.run("store_wire_psm",{"x19":psm,"x21":0x1000})
            self.assertEqual(pc,EXTERNALS["register_resume"])
            self.assertEqual(mem[0x1004]+256*mem[0x1005],real)
            pc,r,_=m.run("real_security_registration",{"x0":1,"x3":0x36,"x4":psm,"x5":22,"x6":33})
            self.assertEqual((pc,r["x4"],r["x3"],r["x5"],r["x6"],r["x8"]),(EXTERNALS["sec_reg_resume"],real,0x36,22,33,1))
            pc,r,mem=m.run("real_security_access",{"x0":100,"x1":psm,"x2":1,"x3":200,"x4":300,"x18":1000,"x30":400})
            self.assertEqual((pc,r["x1"],r["x0"],r["x2"],r["x3"],r["x4"],r["x18"]),(EXTERNALS["sec_access_resume"],real,100,1,200,300,1008))

    def test_incoming_and_outgoing(self):
        for m,enabled in ((self.probe,False),(self.receiver,True)):
            for addr in [self.mac,bytes(6),bytes.fromhex("123456789ABD"),bytes.fromhex("133456789ABC")]:
                for is_registered in (0,1):
                    mem={0x1000+0x38+i:b for i,b in enumerate(addr)}
                    mem[EXTERNALS["hd_reg_flag"]]=is_registered
                    for psm in (0x11,0x13,0x01,0x19,0xf011,0xf013,0xffff):
                        pc,r,_=m.run("route_incoming",{"x0":psm,"x19":0x1000,"x30":0x1111},mem)
                        if psm in ALIASES.values():
                            self.assertEqual((pc,r["x0"]),(0x1111,0))
                        else:
                            expected=ALIASES.get(psm,psm) if enabled and is_registered and addr==self.mac else psm
                            self.assertEqual((pc,r["x0"]),(EXTERNALS["lookup_rcb"],expected))
                    mem={0x2000+i:b for i,b in enumerate(addr)}
                    for psm in (0x11,0x13,0xf011,0xf013,0x19,0xffff):
                        pc,r,_=m.run("guard_outgoing",{"x0":psm,"x1":0x2000,"x2":0x36,"x18":0x3000,"x30":0x1111},mem)
                        allow=psm not in ALIASES.values() or (enabled and addr==self.mac)
                        self.assertEqual(pc,EXTERNALS["connect_resume"] if allow else 0x1111)
                        self.assertEqual(r["x0"],psm if allow else 0)
                        self.assertEqual(r["x18"],0x3008 if allow else 0x3000)
                        self.assertEqual(r["x2"],0x36)

    def test_dynamic_routes_only_native_hidd_peer(self):
        _,sym,dis=assemble(parse_mac("dynamic"))
        m=Machine(dis,sym)
        other=bytes.fromhex("020000000001")
        # Changing the native peer in memory changes routing without changing code.
        # Unknown, old, zero, and unregistered peers must not enter HID Device.
        for selected in (bytes(6),self.mac,other):
            for remote in (bytes(6),self.mac,other,bytes.fromhex("020000000002")):
                for registered in (0,1):
                    mem={EXTERNALS["hd_peer"]+i:b for i,b in enumerate(selected)}
                    mem.update({0x1038+i:b for i,b in enumerate(remote)})
                    mem.update({0x2000+i:b for i,b in enumerate(remote)})
                    mem[EXTERNALS["hd_reg_flag"]]=registered
                    matches=bool(registered and any(selected) and remote==selected)
                    for psm in (0x11,0x13,0x01,0x19,0xf011,0xf013,0xffff):
                        pc,r,_=m.run("route_incoming",{"x0":psm,"x19":0x1000,"x30":0x1111},mem)
                        if psm in ALIASES.values():
                            self.assertEqual((pc,r["x0"]),(0x1111,0))
                        else:
                            self.assertEqual((pc,r["x0"]),(EXTERNALS["lookup_rcb"],ALIASES.get(psm,psm) if matches else psm))
                        pc,r,_=m.run("guard_outgoing",{"x0":psm,"x1":0x2000,"x2":0x36,"x18":0x3000,"x30":0x1111},mem)
                        allow=psm not in ALIASES.values() or matches
                        self.assertEqual((pc,r["x0"],r["x18"],r["x2"]),(EXTERNALS["connect_resume"],psm,0x3008,0x36) if allow else (0x1111,0,0x3000,0x36))

    def test_dynamic_reproducibility(self):
        if self.original is None:self.skipTest("Set JCD_ORIGINAL_SO to the exact original for firmware hash tests")
        image,_,patches=make_patch(self.original,parse_mac("dynamic"))
        self.assertEqual(__import__("hashlib").sha256(image).hexdigest(),"80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491")
        self.assertEqual(len(patches),15)

class AppProbeTest(unittest.TestCase):
    """DualRolePatch.java must look for the hooks this generator really writes."""
    def test_app_constants(self):
        java=(HERE.parent/"app/src/main/java/com/rdapps/gamepad/ds4/DualRolePatch.java").read_text()
        app={k:int(v,16) for k,v in re.findall(r"int (\w+_HOST_\w+) = (0x[0-9a-f]+);",java)}
        generator=(HERE/"patch_dual_role.py").read_text()
        stock={int(a,16):int(b,16) for a,b in re.findall(r"(0x[0-9a-f]+): \((0x[0-9a-f]+),",generator)}
        self.assertEqual(stock[app["DISABLE_HOST_OFFSET"]],app["DISABLE_HOST_STOCK"])
        self.assertEqual(stock[app["RESTORE_HOST_OFFSET"]],app["RESTORE_HOST_STOCK"])
        self.assertIn("branch(0x61f65c,0x61f044,True)",generator)
        self.assertEqual(branch(0x61f65c,0x61f044,True),app["DISABLE_HOST_PATCHED"])
        self.assertIn("0x62099c: (0x9400ad12, 0xd503201f)",generator)
        self.assertEqual(0xd503201f,app["RESTORE_HOST_PATCHED"])

if __name__=="__main__": unittest.main(verbosity=2)
