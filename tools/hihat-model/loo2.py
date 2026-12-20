import sys,pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from synth import *
from build import build,level_table,NWIN
cal=pickle.load(open(WORK+'/cal.pkl','rb')); Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']
def env(x):
    E,t=band_env(x,240,NWIN); return E
def smooth(E,k=8):  # 40 ms smoothing in power, then dB
    P=10**(E/10); c=np.cumsum(np.r_[np.zeros((1,P.shape[1])),P],0); n=len(P)//k*k
    return 10*np.log10((c[k:n+1:k]-c[0:n-k+1:k])/k+1e-12)
def err(E,R):
    E=smooth(E);R=smooth(R); n=min(len(E),len(R)); tot=10*np.log10((10**(R[:n]/10)).sum(1)); m=tot>tot.max()-45
    te=10*np.log10((10**(E[:n]/10)).sum(1)).max()
    return np.mean(np.abs((E[:n][m]-te)-(R[:n][m]-tot.max())))
full=HatModel(build(),cal,Q)
for hide in [2,4,6]:
    lv=LEVELS[hide]; fs=files(lv)
    floor=[]
    for i in range(4):
        ref=level_table(lv,'F',exclude=(i,)); x=load(fs[i]); floor.append(err(env(x[onset(x):]),ref))
    ref=level_table(lv,'F')
    H=HatModel(build(exclude_level=lv),cal,{k:v for k,v in Q.items() if k[0]!=hide})
    best=min(((err(env(H.render(o,1.0,seed=0)),ref),o) for o in np.linspace(hide-0.8,hide+0.8,9)))
    em=np.mean([err(env(H.render(best[1],1.0,seed=s)),ref) for s in range(3)])
    ek=np.mean([err(env(full.render(hide,1.0,seed=s)),ref) for s in range(3)])
    lo=files(LEVELS[hide-1]); hi=files(LEVELS[hide+1]); ex=[]
    for a,b in zip(lo[:4],hi[:4]):
        A=load(a);A=A[onset(A):];B=load(b);B=B[onset(B):];n=max(len(A),len(B))
        A=np.pad(A,(0,n-len(A)));B=np.pad(B,(0,n-len(B)))
        ex.append(min(err(env(np.sqrt(1-w)*A+np.sqrt(w)*B),ref) for w in np.linspace(.1,.9,9)))
    print(f'{lv}: real take vs others {np.mean(floor):.2f} | model knowing level {ek:.2f} | model predicting {em:.2f} (best o {best[1]:.1f}) | crossfade {np.mean(ex):.2f}  (mean abs dB)')
