#!/usr/bin/env python3
"""Verify reception on the tablet from a local Bluetooth HCI snoop/bugreport.
Read-only; do not share the full capture (it can include sensitive Bluetooth traffic).
Requires a capture containing the classic ACL Connection Complete for the phone.
"""
import argparse
import collections
import io
import pathlib
import struct
import zipfile
from switch_sim import decode_full, ACKS

def records(f):
    header=f.read(16)
    if len(header)!=16 or header[:8]!=b'btsnoop\0' or struct.unpack('>II',header[8:])!=(1,1002):
        raise ValueError('Expected btsnoop v1 HCI UART (1002)')
    while True:
        head=f.read(24)
        if not head: return
        if len(head)!=24: raise ValueError('Truncated record header')
        original,size,flags,drops,ts=struct.unpack('>IIIIQ',head)
        if size>2**20 or size>original: raise ValueError('Invalid record length')
        data=f.read(size)
        if len(data)!=size: raise ValueError('Truncated record')
        if size==original: yield flags,ts,data

def analyze(f,mac):
    handles=set()
    fragments={}
    connections=0
    reports=collections.Counter()
    acks=collections.Counter()
    states=set()
    first=last=None
    imu_states=set()
    for flags,ts,data in records(f):
        if not data or not flags&1: continue  # controller → tablet host only
        if data[0]==4:
            if len(data)>=14 and data[1]==3 and data[3]==0: # classic Connection Complete
                handle=int.from_bytes(data[4:6],'little')&0xfff
                if data[6:12]==mac:
                    handles.add(handle);connections+=1
                else:
                    handles.discard(handle);fragments.pop(handle,None)
            elif len(data)>=7 and data[1]==5: # Disconnection Complete
                handle=int.from_bytes(data[4:6],'little')&0xfff
                handles.discard(handle);fragments.pop(handle,None)
            continue
        if data[0]!=2 or len(data)<5: continue
        h,n=struct.unpack_from('<HH',data,1)
        handle=h&0xfff
        if handle not in handles or len(data)!=5+n: continue
        pb=(h>>12)&3
        chunk=data[5:]
        if pb==1:
            if handle not in fragments:continue
            chunk=fragments.pop(handle)+chunk
        else:
            fragments.pop(handle,None)
        if len(chunk)<4:continue
        size,cid=struct.unpack_from('<HH',chunk)
        if len(chunk)<4+size:
            fragments[handle]=chunk;continue
        if len(chunk)!=4+size or cid<0x40:continue
        p=chunk[4:]
        if len(p)<2 or p[0]!=0xa1:continue
        rid=p[1]; payload=p[2:]
        if (rid==0x3f and len(payload)==11) or (rid in (0x21,0x30) and len(payload)==48):
            reports[rid]+=1
            if rid==0x21 and payload[13] in ACKS and payload[12]==ACKS[payload[13]]:
                acks[payload[13]]+=1
            if rid==0x30:
                states.add(decode_full(payload))
                imu_states.add(payload[12:48])
                first=ts if first is None else first; last=ts
    return connections,reports,acks,states,imu_states,first,last

def capture(path):
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            candidates=[n for n in z.namelist() if pathlib.PurePosixPath(n).name=='btsnoop_hci.log']
            if len(candidates)!=1:
                raise ValueError('No unique full btsnoop_hci.log in bugreport; use the raw capture or Linux hidraw')
            with z.open(candidates[0]) as f: yield f
    else:
        with open(path,'rb') as f: yield f

def self_test():
    mac=bytes.fromhex('85d1df9c5480')
    h=1
    def rec(d,ts):
        return struct.pack('>IIIIQ',len(d),len(d),1,0,ts)+d
    ev=bytes([4,3,11,0,1,0])+mac+bytes([1,0])
    payload=b'\xa1\x30'+bytes(48)
    l2=struct.pack('<HH',len(payload),0x40)+payload
    def acl(p,pb):
        return b'\x02'+struct.pack('<HH',h|(pb<<12),len(p))+p
    raw=b'btsnoop\0'+struct.pack('>II',1,1002)+rec(ev,0)+rec(acl(l2[:25],2),1)+rec(acl(l2[25:],1),2)
    result=analyze(io.BytesIO(raw),mac)
    assert result[0]==1 and result[1][0x30]==1 and len(result[3])==1
    assert analyze(io.BytesIO(raw),b'\0'*6)[1][0x30]==0
    print('HCI direction / peer / ACL fragmentation fixtures PASS')

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('capture',nargs='?')
    p.add_argument('--phone-mac')
    p.add_argument('--self-test',action='store_true')
    a=p.parse_args()
    if a.self_test:self_test();return 0
    if not a.capture or not a.phone_mac:p.error('capture and --phone-mac required')
    try:
        mac=bytes.fromhex(a.phone_mac.replace(':',''))[::-1]
        if len(mac)!=6:raise ValueError('Invalid MAC')
        for f in capture(a.capture):
            connections,reports,acks,states,imu,first,last=analyze(f,mac)
        print('Classic connections matching phone MAC:',connections)
        print('Actual tablet HCI input reports:',{f'{k:02X}':v for k,v in reports.items()})
        print('Valid Nintendo ACKs:',{f'{k:02X}':v for k,v in acks.items()})
        print('Distinct full button/stick states:',len(states),'Distinct IMU payloads:',len(imu))
        if first is not None and last>first:
            print('Observed average full report rate: %.1f Hz'%((reports[0x30]-1)*1e6/(last-first)))
        if not connections:print('Inconclusive: capture must start before A53 connection.')
        elif not reports:print('No complete matching input reports captured. Check full snoop or Linux hidraw.')
        return 0 if connections and reports else 1
    except (OSError,ValueError,zipfile.BadZipFile) as e:
        print('Inconclusive:',e);return 1
if __name__=='__main__':raise SystemExit(main())
