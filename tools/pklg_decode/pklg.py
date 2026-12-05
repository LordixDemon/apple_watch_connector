import struct,sys
def records(path):
    d=open(path,'rb').read(); i=0
    while i+13<=len(d):
        (n,)=struct.unpack('>I',d[i:i+4])
        if n<9 or i+4+n>len(d): break
        sec,usec=struct.unpack('>II',d[i+4:i+12]); t=d[i+12]; p=d[i+13:i+4+n]
        yield sec+usec/1e6,t,p; i+=4+n
if __name__=='__main__':
    from collections import Counter
    c=Counter(); first=None
    for ts,t,p in records(sys.argv[1]):
        c[t]+=1; first=first or ts; last=ts
    print(dict(c),'span s',round(last-first,1))
