#!/usr/bin/env python3
"""Nintendo HID host test: verify A53 app traces or exercise a Linux hidraw link.
No console emulation, no pairing key manipulation, no firmware writes.
"""
import argparse
import os
import pathlib
import re
import select
import sys
import time

# Same limited, non-destructive test scenario as the Android app.
COMMANDS = (
    (0x02,), (0x08, 0), (0x10, 0x3D, 0x60, 0, 0, 18),
    (0x30, 1), (0x40, 0), (0x48, 1), (0x03, 0x30)
)
ACKS = {0x02: 0x82, 0x10: 0x90, 0x08: 0x80, 0x30: 0x80,
        0x40: 0x80, 0x48: 0x80, 0x03: 0x80}

def command(counter, sub):
    assert 1 <= len(sub) <= 38
    p = bytearray(49)
    p[0:10] = bytes([1, counter & 15, 0, 1, 0x40, 0x40, 0, 1, 0x40, 0x40])
    p[10:10+len(sub)] = bytes(sub)
    return bytes(p)

def validate_ack(p, sub):
    if len(p) != 48 or p[13] != sub[0]:
        return False, "wrong length/subcommand"
    if p[12] != ACKS[sub[0]]:
        return False, f"ACK 0x{p[12]:02X}, expected 0x{ACKS[sub[0]]:02X}"
    if sub[0] == 2 and p[16] != 3:
        return False, "not Pro Controller type 0x03"
    if sub[0] == 0x10 and p[14:19] != bytes(sub[1:]):
        return False, "SPI address/length mismatch"
    return True, f"ACK 0x{p[12]:02X}"

def decode_full(p):
    if len(p) != 48:
        raise ValueError(f"0x30 payload length {len(p)}, expected 48")
    def stick(i):
        return (p[i] | ((p[i+1] & 15) << 8), (p[i+1] >> 4) | (p[i+2] << 4))
    return (p[2:5].hex(), stick(5), stick(8))

def trace_lines(lines):
    # Limit analysis to last explicit simulator selection, if present.
    start = max((i for i,line in enumerate(lines) if "Simulator selected (session only)" in line), default=-1)
    pending = {}
    seen = set()
    acks = {}
    full = []
    for line in lines[start+1:]:
        m = re.search(r'\bRX id=([0-9A-Fa-f]{2}) data=([0-9A-Fa-f]+)', line)
        if m and int(m[1],16)==1:
            raw = bytes.fromhex(m[2])
            if len(raw)==48:
                for sub in COMMANDS:
                    if raw[9:9+len(sub)] == bytes(sub):
                        pending[sub[0]] = sub
                        seen.add(sub[0])
        m = re.search(r'\bTX id=([0-9A-Fa-f]{2}) accepted=(true|false) data=([0-9A-Fa-f]+)', line)
        if not m or m[2] != 'true':
            continue
        rid,p = int(m[1],16), bytes.fromhex(m[3])
        if rid==0x21 and len(p)>=14 and p[13] in pending:
            sub=pending.pop(p[13])
            acks[sub[0]]=validate_ack(p,sub)
        elif rid==0x30 and len(p)==48 and 3 in acks and acks[3][0]:
            full.append(decode_full(p))
    print("A53-side trace (accepted = Android queued; NOT proof of reception on tablet)")
    for sub in COMMANDS:
        code=sub[0]; ok,why=acks.get(code,(False,"no valid reply" if code in seen else "request not seen"))
        print(f"{code:02X}: {'PASS' if ok else 'FAIL'} {why}")
    print(f"Full reports sampled after mode ACK: {len(full)}; distinct input states: {len(set(full))}")
    if full: print("Last input:",full[-1])
    return all(acks.get(sub[0],(False,))[0] for sub in COMMANDS) and bool(full)

def hidraw(path,seconds):
    # Refuse unrelated devices by checking for the Nintendo descriptor report IDs.
    name=pathlib.Path(path).name
    if not re.fullmatch(r'hidraw\d+',name): raise ValueError("use /dev/hidrawN")
    info=pathlib.Path('/sys/class/hidraw')/name/'device'
    descriptor=(info/'report_descriptor').read_bytes()
    if not all(bytes((0x85,i)) in descriptor for i in (0x01,0x21,0x30,0x3f)):
        raise ValueError("device descriptor is not the expected Nintendo HID descriptor")
    fd=os.open(path,os.O_RDWR|os.O_NONBLOCK)
    try:
        # Flush previously queued input.
        while select.select([fd],[],[],0)[0]: os.read(fd,4096)
        for i,sub in enumerate(COMMANDS):
            data=command(i,sub)
            if os.write(fd,data)!=len(data): raise OSError("short HID write")
            deadline=time.monotonic()+4
            reply=None
            while time.monotonic()<deadline:
                if not select.select([fd],[],[],max(0,deadline-time.monotonic()))[0]: break
                data=os.read(fd,4096)
                if len(data)>=15 and data[0]==0x21 and data[14]==sub[0]:
                    reply=data[1:];break
            ok,why=validate_ack(reply,sub) if reply is not None else (False,"no reply")
            print(f"{sub[0]:02X}: {'PASS' if ok else 'FAIL'} {why}",flush=True)
            if not ok: return False
        print("Move DS4 sticks and press buttons now; reading real 0x30 HID input.",flush=True)
        end=time.monotonic()+seconds; last=None; count=0; changes=0
        while time.monotonic()<end:
            if not select.select([fd],[],[],max(0,end-time.monotonic()))[0]:break
            data=os.read(fd,4096)
            if len(data)!=49 or data[0]!=0x30:continue
            state=decode_full(data[1:]);count+=1
            if state!=last: changes+=1; last=state; print(state,flush=True)
        print(f"Actual received full reports: {count}; changed states: {changes}")
        return count>0
    finally:
        os.close(fd)

def self_test():
    assert command(17,(2,))[:11].hex()=='0101000140400001404002'
    assert len(command(0,(3,0x30)))==49
    lines=["Simulator selected (session only): test"]
    for i,sub in enumerate(COMMANDS):
        p=bytearray(48);p[12]=ACKS[sub[0]];p[13]=sub[0]
        if sub[0]==2:p[16]=3
        if sub[0]==0x10:p[14:19]=bytes(sub[1:])
        assert validate_ack(p,sub)[0]
        lines.extend([f'RX id=01 data={command(i,sub)[1:].hex()}',f'TX id=21 accepted=true data={p.hex()}'])
    p=bytearray(48);p[5:8]=bytes([0,8,128]);p[8:11]=p[5:8]
    assert decode_full(p)==('000000',(2048,2048),(2048,2048))
    lines.append(f'TX id=30 accepted=true data={p.hex()}')
    assert trace_lines(lines)
    print("Simulator packet / ACK / trace fixtures PASS")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    mode=parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--self-test',action='store_true')
    mode.add_argument('--log',help='A53 JCD-SwitchSim log file (or - for stdin)')
    mode.add_argument('--hidraw',help='explicit Linux Nintendo HID device, /dev/hidrawN')
    parser.add_argument('--seconds',type=int,default=20,help='duration for input monitoring in hidraw mode')
    args=parser.parse_args()
    if args.self_test:self_test();return 0
    if args.log:
        lines=sys.stdin.readlines() if args.log=='-' else pathlib.Path(args.log).read_text(errors="replace").splitlines()
        return 0 if trace_lines(lines) else 1
    try:return 0 if hidraw(args.hidraw,max(1,min(300,args.seconds))) else 1
    except (OSError,ValueError) as e: print(e,file=sys.stderr);return 1
if __name__=='__main__':raise SystemExit(main())
