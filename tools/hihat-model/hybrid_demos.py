# Listening files for the hybrid hat next to the synth model and the crossfade.
#   python hybrid_demos.py OUTDIR
import sys,pickle,os; sys.path.insert(0,os.path.dirname(__file__))
import hybrid
from synth import *
from build import build
OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True)
cal=pickle.load(open(WORK+'/cal.pkl','rb')); Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']
M=build(); M3=build(only=(0,4,8)); H=HatModel(M,cal,Q)
cache={}
def take(li,dyn,k):
    fs=files(LEVELS[li],dyn); key=(li,dyn,k%len(fs))
    if key not in cache: x=load(fs[k%len(fs)]); cache[key]=x[max(0,onset(x)-48):]
    return cache[key]
def hit(o,vel,k,maxdur,mode):
    if mode=='hybrid':  return hybrid.render(M,o,vel,k,maxdur=maxdur).mean(1)*(0.35+0.65*vel)
    if mode=='hybrid3': return hybrid.render(M3,o,vel,k,maxdur=maxdur).mean(1)*(0.35+0.65*vel)
    if mode=='model':   return H.render(o,vel,seed=k,maxdur=maxdur)*(0.35+0.65*vel)
    dyn='F' if vel>0.6 else 'P'
    if mode=='three':
        li=0 if o<2.7 else (4 if o<5.4 else 8); return take(li,dyn,k)*vel
    j=min(int(np.floor(o)),7); w=o-j
    A=take(j,dyn,k);B=take(j+1,dyn,k); n=max(len(A),len(B))
    return (np.sqrt(1-w)*np.pad(A,(0,n-len(A)))+np.sqrt(w)*np.pad(B,(0,n-len(B))))*vel
def sequence(events,total,mode):
    out=np.zeros(int(total*SR)+SR)
    cuts=[int(t*SR) for t,_,_ in events][1:]+[len(out)]
    for k,((t,o,v),c) in enumerate(zip(events,cuts)):
        a=int(t*SR); y=hit(o,v,k,(c-a)/SR+0.05,mode)[:c-a+int(.04*SR)].copy()
        if len(y)>c-a: f=len(y)-(c-a); y[c-a:]*=np.linspace(1,0,f)
        out[a:a+len(y)]+=y[:len(out)-a]
    return out[:int(total*SR)]
def write(name,x,ref=None):
    r=np.sqrt(np.mean(x**2)); x=x*((ref/r) if ref else 0.25/np.abs(x).max()); pk=np.abs(x).max()
    if pk>0.95: x*=0.95/pk
    sf.write(f'{OUT}/{name}.wav',x.astype(np.float32),SR,subtype='PCM_16'); return np.sqrt(np.mean(x**2))
sweep=[(i*0.9,i*0.5,1.0) for i in range(17)]
step=60/100/2; ev=[]
for i in range(128):
    ph=i/127; ev.append((i*step,8*(1-abs(2*ph-1)),1.0 if i%2==0 else 0.55))
for name,events,total in [('sweep',sweep,17*0.9+1.5),('groove',ev,128*step+1.0)]:
    rr=write(f'{name}-1-hybrid',sequence(events,total,'hybrid'))
    write(f'{name}-2-hybrid-from-3-recordings',sequence(events,total,'hybrid3'),rr)
    write(f'{name}-3-synth-model',sequence(events,total,'model'),rr)
    write(f'{name}-4-crossfade-9-samples',sequence(events,total,'cross'),rr)
    write(f'{name}-5-three-samples',sequence(events,total,'three'),rr)
    print(name,'done',flush=True)
# the last quarter of the pedal travel in fine steps (6 -> fully open)
fine=[(i*0.9,6+i*0.2,1.0) for i in range(11)]
rr=write('open-end-1-hybrid',sequence(fine,11*0.9+2.5,'hybrid'))
write('open-end-4-crossfade-9-samples',sequence(fine,11*0.9+2.5,'cross'),rr)
