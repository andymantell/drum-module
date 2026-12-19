# For each openness level and band: how much of the energy must be noise for the model to be as noisy as the real hat.
import sys,pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
from tonal import flat
from build import build
def band_noise(n,rng):
    X=np.fft.rfft(rng.standard_normal(n)); fr=np.fft.rfftfreq(n,1/SR); out=[]
    for b in range(len(EDGES)-1):
        m=(fr>=EDGES[b])&(fr<EDGES[b+1]); y=np.fft.irfft(X*m,n); out.append(y/np.sqrt(np.mean(y**2)))
    return np.array(out)
def carriers(M,n,rng):
    t=np.arange(n)/SR; out=np.zeros((len(EDGES)-1,n))
    ph=rng.uniform(0,2*np.pi,len(M['f']))
    for k in range(len(M['f'])): out[M['band'][k]]+=M['amp'][k]*np.sin(2*np.pi*M['f'][k]*t+ph[k])
    return out/np.sqrt(np.mean(out**2,1,keepdims=True))
if __name__=='__main__':
    M=build(); rng=np.random.default_rng(3); n=SR
    C=carriers(M,n,rng); Nz=band_noise(n,rng)
    qs=np.linspace(0,1,21); F=[]
    for q in qs:
        x=(np.sqrt(1-q)*C+np.sqrt(q)*Nz)  # bands x n
        fl=np.mean([flat(x.sum(0),t0) for t0 in np.linspace(0.05,0.85,9)],0); F.append(fl)
    F=np.array(F)  # q x bands
    Q={}
    for dyn in ['F','P']:
        for li,lv in enumerate(LEVELS):
            xs=[]
            for f in files(lv,dyn)[:5]:
                x=load(f); xs.append(x[onset(x):])
            tgt=np.mean([np.mean([flat(x,t0) for x in xs if flat(x,t0) is not None],0) for t0 in [0.03,0.08]],0)
            q=np.array([np.interp(tgt[b],F[:,b],qs) for b in range(F.shape[1])])  # F rises with q
            Q[(li,dyn)]=q
            print(dyn,f'{lv:10s} noise share lo/mid/hi {q[:8].mean():.2f} {q[8:20].mean():.2f} {q[20:].mean():.2f}')
    pickle.dump(dict(Q=Q,F=F,qs=qs),open(WORK+'/noiseq.pkl','wb'))
    print('flatness range per band at q=0:',F[0].round(2)[::6],' q=1:',F[-1].round(2)[::6])
