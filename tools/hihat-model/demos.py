import sys,pickle,os; sys.path.insert(0,__import__('os').path.dirname(__file__))
from synth import *
from build import build
OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True)
cal=pickle.load(open(WORK+'/cal.pkl','rb')); Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']; H=HatModel(build(),cal,Q)
rng=np.random.default_rng(7)
H3=HatModel(build(only=(0,4,8)),cal,{k:v for k,v in Q.items() if k[0] in (0,4,8)})
cache={}
def take(li,dyn,k):
    fs=files(LEVELS[li],dyn); key=(li,dyn,k%len(fs))
    if key not in cache: x=load(fs[k%len(fs)]); cache[key]=x[max(0,onset(x)-48):]
    return cache[key]
def sample_hit(o,vel,k,mode):
    dyn='F' if vel>0.6 else 'P'
    if mode=='three':   # typical kit: closed / half / open zones
        li=0 if o<2.7 else (4 if o<5.4 else 8); return take(li,dyn,k)*vel
    j=min(int(np.floor(o)),7); w=o-j
    A=take(j,dyn,k);B=take(j+1,dyn,k); n=max(len(A),len(B))
    return (np.sqrt(1-w)*np.pad(A,(0,n-len(A)))+np.sqrt(w)*np.pad(B,(0,n-len(B))))*vel
def model_hit(o,vel,k,maxdur,HH=None):
    return (HH or H).render(o,vel,seed=k,maxdur=maxdur)*(0.35+0.65*vel)
def sequence(events,total,mode):
    out=np.zeros(int(total*SR)+SR)
    cuts=[int(t*SR) for t,_,_ in events][1:]+[len(out)]
    for k,((t,o,v),c) in enumerate(zip(events,cuts)):
        a=int(t*SR); maxdur=(c-a)/SR+0.05
        y=model_hit(o,v,k,maxdur) if mode=='model' else (model_hit(o,v,k,maxdur,H3) if mode=='model3' else sample_hit(o,v,k,mode))
        y=y[:c-a+int(.04*SR)].copy()
        if len(y)>c-a:  # the next hit chokes this one over 40 ms (one pair of plates)
            f=len(y)-(c-a); y[c-a:]*=np.linspace(1,0,f)
        out[a:a+len(y)]+=y[:len(out)-a]
    return out[:int(total*SR)]
def write(name,x,ref_rms=None):
    r=np.sqrt(np.mean(x**2)); g=(ref_rms/r) if ref_rms else 0.25/np.abs(x).max()
    x=x*g; pk=np.abs(x).max()
    if pk>0.95: x*=0.95/pk
    sf.write(f'{OUT}/{name}.wav',x.astype(np.float32),SR,subtype='PCM_16'); return np.sqrt(np.mean(x**2))
# 1) slow pedal sweep: 17 hits, closed -> open in half steps, 0.9 s apart
sweep=[(i*0.9,i*0.5,1.0) for i in range(17)]
# 2) groove: 8ths at 100 bpm, pedal opens over 8 bars then closes over 8 bars, accents on the beat
step=60/100/2; ev=[]
for i in range(128):
    ph=i/127; o=8*(1-abs(2*ph-1)); ev.append((i*step,o,1.0 if i%2==0 else 0.55))
for name,events,total in [('sweep',sweep,17*0.9+1.5),('groove',ev,128*step+1.0)]:
    m=sequence(events,total,'model'); rr=write(f'{name}-1-model',m)
    write(f'{name}-2-crossfade-9-samples',sequence(events,total,'cross'),rr)
    write(f'{name}-3-three-samples',sequence(events,total,'three'),rr)
    write(f'{name}-4-model-from-3-levels',sequence(events,total,'model3'),rr)
    print(name,'done')
# 3) the nine real levels, for reference
real=[(i*1.2,float(i),1.0) for i in range(9)]
write('levels-real-9',sequence(real,9*1.2+1.5,'cross'))
write('levels-model-9',sequence(real,9*1.2+1.5,'model'))
print('ok')
