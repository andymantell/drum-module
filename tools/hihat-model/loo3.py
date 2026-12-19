# Model built from only closed, half (SemiOpen4) and open, like a typical kit. Predict the 6 levels it never saw.
import sys,pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from synth import *
from build import build,level_table
from build import NWIN
def env(x):
    E,t=band_env(x,240,NWIN); return E
def smooth(E,k=8):  # 40 ms smoothing in power, then dB
    P=10**(E/10); c=np.cumsum(np.r_[np.zeros((1,P.shape[1])),P],0); n=len(P)//k*k
    return 10*np.log10((c[k:n+1:k]-c[0:n-k+1:k])/k+1e-12)
def err(E,R):
    E=smooth(E);R=smooth(R); n=min(len(E),len(R)); tot=10*np.log10((10**(R[:n]/10)).sum(1)); m=tot>tot.max()-45
    te=10*np.log10((10**(E[:n]/10)).sum(1)).max()
    return np.mean(np.abs((E[:n][m]-te)-(R[:n][m]-tot.max())))
cal=pickle.load(open(WORK+'/cal.pkl','rb')); Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']
ONLY=(0,4,8)
H=HatModel(build(only=ONLY),cal,{k:v for k,v in Q.items() if k[0] in ONLY})
for hide in [1,2,3,5,6,7]:
    ref=level_table(LEVELS[hide],'F'); a=0 if hide<4 else 4; b=a+4
    best=min(((err(env(H.render(o,1.0,seed=0)),ref),o) for o in np.linspace(a+0.25,b-0.25,8)))
    em=np.mean([err(env(H.render(best[1],1.0,seed=s)),ref) for s in range(2)])
    ex=[]
    for A,B in zip(files(LEVELS[a])[:3],files(LEVELS[b])[:3]):
        A=load(A);A=A[onset(A):];B=load(B);B=B[onset(B):];n=max(len(A),len(B))
        A=np.pad(A,(0,n-len(A)));B=np.pad(B,(0,n-len(B)))
        ex.append(min(err(env(np.sqrt(1-w)*A+np.sqrt(w)*B),ref) for w in np.linspace(.1,.9,9)))
    print(f'{LEVELS[hide]}: model {em:.2f} dB (o {best[1]:.2f}) | crossfade of {LEVELS[a]}+{LEVELS[b]} {np.mean(ex):.2f} dB',flush=True)
