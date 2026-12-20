# Checks the app's hybrid engine against this folder's reference maths, from the
# same .hyb file and the same takes.
#   python check_hybrid.py <file.hyb> <kit folder> <render helper>
# The helper is a small program around HybridHat (see docs/synth-hihat.md):
#   helper file.hyb kitdir openness velocity seconds out.raw rate fixedTake
import sys,os,struct,subprocess; sys.path.insert(0,os.path.dirname(__file__))
from hybrid import stft_gain,MAXBOOST,MAXCUT
from common import *
path,kit,helper=sys.argv[1:4]; b=open(path,'rb').read()
ver,sr,hop,nL,sub,nB,nF,nT=struct.unpack_from('<8I',b,4); at=36
edges=np.frombuffer(b,'<f4',nB+1,at); at+=4*(nB+1); base,step=struct.unpack_from('<2f',b,at); at+=8
T=base+step*np.frombuffer(b,np.uint8,nL*2*nF*nB,at).reshape(nL,2,nF,nB).astype(float); at+=nL*2*nF*nB
takes={}
for i in range(nT):
    lv,dy,start,fr,nl=struct.unpack_from('<5I',b,at); at+=20; name=b[at:at+nl].decode(); at+=nl
    E=base+step*np.frombuffer(b,np.uint8,fr*nB,at).reshape(fr,nB).astype(float); at+=fr*nB
    takes.setdefault((lv//sub,dy),[]).append((name,start,E))
R=(nL-1)//sub+1
def ref(o,vel,fixed):
    p=o*(R-1); j=min(int(p),R-2); w=p-j; pos=o*(nL-1); l0=min(int(pos),nL-2); wl=pos-l0
    wd=min(1,max(0,(vel-33)/64)); dyn=1 if vel>=66 else 0
    tgt=(1-wd)*((1-wl)*T[l0,0]+wl*T[l0+1,0])+wd*((1-wl)*T[l0,1]+wl*T[l0+1,1])
    def take(rec):
        lst=takes[(rec,dyn)]; name,start,E=lst[fixed%len(lst)]
        x=load(kit+'/'+name,mono=False)[start:]; x=x[:len(E)*hop+1024]
        Ef=np.full((nF,nB),base-100.0); Ef[:len(E)]=E; return x,Ef
    xu,Su=take(j+1); n=min(nF,len(xu)//hop)
    gotu=np.clip(tgt[:n]-Su[:n],MAXCUT,MAXBOOST)
    if w>=0.9999: y=stft_gain(xu,10**(gotu/20),hop)
    else:
        xl,Sl=take(j); xl=np.pad(xl,((0,max(0,len(xu)-len(xl))),(0,0)))[:len(xu)]
        want=tgt[:n]-Sl[:n]; got=np.clip(want,MAXCUT,MAXBOOST); a=np.minimum(1,10**((got-want)/10))
        y=stft_gain(xl,np.sqrt(1-w)*10**(got/20),hop)+stft_gain(xu,10**(gotu/20)*np.sqrt(1-(1-w)*a),hop)
    return y*10**(-15/20)*(vel/127)**2
worst=-999
for o,vel,fixed in [(0,110,0),(0.3,110,1),(0.5,50,0),(0.72,97,2),(0.95,120,1),(1.0,110,0)]:
    y=ref(o,vel,fixed); secs=min(3.0,len(y)/SR-0.05)
    subprocess.run([helper,path,kit,str(o),str(vel),str(secs),'/tmp/hyb_check.raw',str(SR),str(fixed)],check=True,stderr=subprocess.DEVNULL)
    c=np.fromfile('/tmp/hyb_check.raw',np.float32).reshape(-1,2).astype(float); n=min(len(c),len(y))
    e=10*np.log10(np.sum((c[:n]-y[:n])**2)/np.sum(y[:n]**2)); worst=max(worst,e)
    print(f'openness {o:.2f} velocity {vel}: engine vs reference error {e:.1f} dB (level {10*np.log10(np.mean(y[:n]**2)):.1f} dB)')
print('worst %.1f dB'%worst); sys.exit(0 if worst<-30 else 1)
