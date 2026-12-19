import sys,pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
def flat(x,t0,N=4096):
    s=x[int(t0*SR):int(t0*SR)+N]
    if len(s)<N: return None
    P=np.abs(np.fft.rfft(s*np.hanning(N)))**2+1e-20; fr=np.fft.rfftfreq(N,1/SR)
    out=[]
    for b in range(len(EDGES)-1):
        m=(fr>=EDGES[b])&(fr<EDGES[b+1]); p=P[m]
        out.append(np.exp(np.mean(np.log(p)))/np.mean(p))
    return np.array(out)
def level_flat(xs,t0):
    v=[flat(x,t0) for x in xs]; v=[a for a in v if a is not None]; return np.mean(v,0)
if __name__=='__main__':
    import soundfile as sf
    for t0 in [0.03,0.15]:
        print('window start',t0)
        for li,lv in enumerate(LEVELS):
            xs=[]
            for f in files(lv)[:5]:
                x=load(f); xs.append(x[onset(x):])
            r=level_flat(xs,t0)
            print(f' {lv:10s} real flatness lo/mid/hi {r[:8].mean():.2f} {r[8:20].mean():.2f} {r[20:].mean():.2f}')
    m,_=sf.read(sys.argv[1])
    for t0 in [0.03,0.15]:
        for li in range(9):
            r=flat(m,li*1.2+t0+0.001)
            print(f' model {t0} {LEVELS[li]:10s} {r[:8].mean():.2f} {r[8:20].mean():.2f} {r[20:].mean():.2f}')
