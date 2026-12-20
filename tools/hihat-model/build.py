# Build the model: carrier modes from the open hat, dB envelope tables per openness level and dynamic.
import sys, pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
from scipy.ndimage import median_filter
HOP=240; NWIN=1024; TMAX=10.0
def level_table(lv,dyn,exclude=()):
    Es=[]; pk=[]
    for i,f in enumerate(files(lv,dyn)):
        if i in exclude: continue
        x=load(f); x=x[max(0,onset(x)-48):]
        E,t=band_env(x,HOP,NWIN); Es.append(10**(E/10))
    n=int(TMAX*SR/HOP)
    P=np.full((n,Es[0].shape[1]),1e-12)
    acc=np.zeros_like(P); cnt=np.zeros((n,1))
    for e in Es:
        m=min(n,len(e)); acc[:m]+=e[:m]; cnt[:m]+=1
    P=acc/np.maximum(cnt,1)
    # beyond the recorded length, keep falling at the last 0.3 s slope
    last=int(min(len(e) for e in Es))
    D=10*np.log10(P+1e-12)
    if last<n:
        k=int(.3*SR/HOP); sl=(D[last-1]-D[last-1-k])/k
        sl=np.minimum(sl,-0.05)
        D[last:]=D[last-1]+sl*np.arange(1,n-last+1)[:,None]
    D=np.maximum(D,D.max()-90)  # clamp: nothing below 90 dB under the peak
    return D  # frames x bands, dB power
def modes_from(level=None,dyn='F',idx=0,maxmodes=1600):
    level=level or LEVELS[-1]
    x=load(files(level,dyn)[idx]); x=x[onset(x):]
    seg=x[int(.03*SR):int(.03*SR)+2**17]; N=len(seg)
    S=np.abs(np.fft.rfft(seg*np.hanning(N))); fr=np.fft.rfftfreq(N,1/SR)
    L=20*np.log10(S+1e-9); floor=median_filter(L,301)
    pk=np.where((L[1:-1]>L[:-2])&(L[1:-1]>=L[2:])&(L[1:-1]>floor[1:-1]+3))[0]+1
    pk=pk[(fr[pk]>EDGES[0])&(fr[pk]<EDGES[-1])]
    # parabolic interpolation
    a,b,c=L[pk-1],L[pk],L[pk+1]; d=0.5*(a-c)/(a-2*b+c); f=(pk+d)*SR/N
    amp=10**((b-0.25*(a-c)*d)/20)
    band=np.searchsorted(EDGES,f)-1
    keep=[]
    nb=len(EDGES)-1
    # allot modes per band proportional to sqrt(bandwidth), keep strongest
    bw=np.diff(EDGES); quota=np.maximum(8,(maxmodes*np.sqrt(bw)/np.sqrt(bw).sum())).astype(int)
    for bnd in range(nb):
        ii=np.where(band==bnd)[0]; ii=ii[np.argsort(-amp[ii])][:quota[bnd]]; keep+=list(ii)
    keep=np.array(sorted(keep))
    f,amp,band=f[keep],amp[keep],band[keep]
    for bnd in range(nb):  # normalise each band's carrier to unit power
        m=band==bnd
        if m.any(): amp[m]/=np.sqrt((amp[m]**2).sum()/2)
    return f,amp,band
def build(exclude_level=None,only=None):
    f,amp,band=modes_from()
    tab={}
    for dyn in ['F','P']:
        for li,lv in enumerate(LEVELS):
            if lv==exclude_level or (only is not None and li not in only): continue
            tab[(li,dyn)]=level_table(lv,dyn)
    return dict(f=f,amp=amp,band=band,tab=tab,hop=HOP)
if __name__=='__main__':
    M=build(); pickle.dump(M,open(WORK+'/model.pkl','wb'))
    print('modes',len(M['f']),'per band',np.bincount(M['band']))
    for k,v in M['tab'].items(): print(k, 'peak dB %.1f'%v.max(), 'frames',v.shape)
