import os,sys,struct; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from pklg import records
f=sys.argv[1]; want=int(sys.argv[2],16)
buf={}
for n,(ts,t,p) in enumerate(records(f)):
    if t not in(2,3): continue
    hf,ln=struct.unpack('<HH',p[:4]); h=hf&0xFFF; pb=(hf>>12)&3; body=p[4:4+ln]
    if h!=want: continue
    if pb in(0,2):
        l2,cid=struct.unpack('<HH',body[:4]); pdu=body[4:]
        if len(pdu)<l2: buf[t]=(cid,l2,bytearray(pdu)); continue
        pdu=pdu[:l2]
    else:
        if t not in buf: continue
        cid,l2,b=buf[t]; b+=body
        if len(b)<l2: continue
        pdu=bytes(b[:l2]); del buf[t]
    d='TX' if t==2 else 'RX'
    if cid==4:
        op=pdu[0]
        if op in(0x12,0x52,0x1B,0x1D) and len(pdu)<=40: print(n,d,'ATT op=%02x'%op,'h=%04x'%struct.unpack('<H',pdu[1:3])[0],'len=%d'%len(pdu[3:]))
        elif op in(0x0A,): print(n,d,'READ h=%04x'%struct.unpack('<H',pdu[1:3])[0])
        elif op==0x0B: print(n,d,'READ_RSP len=%d'%(len(pdu)-1))
        elif op==0x01: print(n,d,'ERR req=%02x code=%02x'%(pdu[1],pdu[4]))
        else: print(n,d,'ATT op=%02x len=%d'%(op,len(pdu)))
    elif cid==6:
        print(n,d,'SMP op=%02x len=%d'%(pdu[0],len(pdu)))
    else:
        print(n,d,'cid=0x%04x len=%d'%(cid,len(pdu)))
