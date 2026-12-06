import os,sys,struct; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from pklg import records
from collections import Counter,defaultdict
f=sys.argv[1]
ATT={0x01:'ERR',0x02:'MTU_REQ',0x03:'MTU_RSP',0x04:'FINFO_REQ',0x05:'FINFO_RSP',0x06:'FBTV_REQ',0x07:'FBTV_RSP',0x08:'RBT_REQ',0x09:'RBT_RSP',0x0A:'READ_REQ',0x0B:'READ_RSP',0x10:'RBG_REQ',0x11:'RBG_RSP',0x12:'WRITE_REQ',0x13:'WRITE_RSP',0x52:'WRITE_CMD',0x1B:'NOTIFY',0x1D:'INDICATE',0x1E:'CONF'}
SMP={1:'PairReq',2:'PairRsp',3:'Confirm',4:'Random',5:'Fail',6:'EncInfo',7:'CentralId',8:'IdInfo',9:'IdAddr',0xA:'SignInfo',0xB:'SecReq',0xC:'PubKey',0xD:'DHKeyChk',0xE:'Keypress'}
buf={}
cidcount=Counter(); rows=[]
n=0
for ts,t,p in records(f):
    n+=1
    if t==0x01 and len(p)>=2 and p[0]==0x3E and p[2] in (1,0xA):  # LE conn complete
        h=struct.unpack('<H',p[4:6])[0]&0xFFF; rows.append((n,'EVT','LE_CONN_COMPLETE handle=0x%03x status=%d'%(h,p[3])))
    if t not in (2,3): continue
    d='TX' if t==2 else 'RX'
    hf,ln=struct.unpack('<HH',p[:4]); h=hf&0xFFF; pb=(hf>>12)&3; body=p[4:4+ln]
    if pb in (0,2):
        if len(body)<4: continue
        l2len,cid=struct.unpack('<HH',body[:4]); pdu=body[4:]
        if len(pdu)<l2len: buf[(h,t)]=(cid,l2len,bytearray(pdu)); continue
        pdu=pdu[:l2len]
    else:
        if (h,t) not in buf: continue
        cid,l2len,b=buf[(h,t)]; b+=body
        if len(b)<l2len: continue
        pdu=bytes(b[:l2len]); del buf[(h,t)]
    cidcount[cid]+=1
    if cid==4 and pdu:
        op=pdu[0]; name=ATT.get(op,hex(op)); extra=''
        if op in (0x12,0x52,0x1B,0x0A,0x0B) and len(pdu)>=3:
            hd=struct.unpack('<H',pdu[1:3])[0] if op!=0x0B else 0
            extra='handle=0x%04x len=%d'%(hd,len(pdu)-3) if op!=0x0B else 'len=%d'%(len(pdu)-1)
        if op in (0x0A,): extra='handle=0x%04x'%struct.unpack('<H',pdu[1:3])[0]
        rows.append((n,d+' h%03x ATT'%h,name+' '+extra))
    elif cid==6 and pdu:
        rows.append((n,d+' h%03x SMP'%h,SMP.get(pdu[0],hex(pdu[0]))+' len=%d'%len(pdu)))
    elif cid>=0x40 or cid in(5,):
        rows.append((n,d+' h%03x cid=0x%04x'%(h,cid),'len=%d'%len(pdu)))
print('cid counts',dict(cidcount))
mode=sys.argv[2] if len(sys.argv)>2 else 'all'
for r in rows:
    if mode=='all' or mode in r[1] or mode in r[2]: print(*r)
