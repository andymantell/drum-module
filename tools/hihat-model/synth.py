import sys, pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
class HatModel:
    def __init__(self,M,cal=None,Q=None):
        self.Q=Q
        self.M=M; self.f=M['f']; self.amp=M['amp']; self.band=M['band']; self.hop=M['hop']
        self.starts=np.r_[0,np.flatnonzero(np.diff(self.band))+1]
        self.bands=self.band[self.starts]
        self.levels=sorted({k[0] for k in M['tab']})
        self.cal=cal if cal is not None else self.calibrate()
    def calibrate(self):
        # dB reading of band_env for a unit-power carrier in each band
        from build import NWIN
        t=np.arange(SR)/SR; rng=np.random.default_rng(0)
        x=np.sin(2*np.pi*self.f[:,None]*t[None,:]+rng.uniform(0,2*np.pi,len(self.f))[:,None])*self.amp[:,None]
        cal=np.zeros(len(EDGES)-1)
        for b in self.bands:
            E,_=band_env(x[self.band==b].sum(0),self.hop,NWIN); cal[b]=np.median(E[5:-10,b])
        return cal
    def qvec(self,o,vel):
        if self.Q is None: return np.zeros(len(EDGES)-1)
        L=sorted({k[0] for k in self.Q}); o=np.clip(o,L[0],L[-1])
        j=min(np.searchsorted(L,o,side='right')-1,len(L)-2); w=(o-L[j])/(L[j+1]-L[j])
        T=lambda d:(1-w)*self.Q[(L[j],d)]+w*self.Q[(L[j+1],d)]
        v=np.clip(vel,0,1); return np.clip((1-v)*T('P')+v*T('F'),0,1)
    def table(self,o,vel):
        L=self.levels; o=np.clip(o,L[0],L[-1])
        j=np.searchsorted(L,o,side='right')-1; j=min(j,len(L)-2)
        w=(o-L[j])/(L[j+1]-L[j])
        T=lambda d:(1-w)*self.M['tab'][(L[j],d)]+w*self.M['tab'][(L[j+1],d)]
        v=np.clip(vel,0,1)
        return (1-v)*T('P')+v*T('F')
    def render(self,o,vel=1.0,lam=0.0,s=0.0,seed=0,floor_db=70,maxdur=10.0,click_db=6.0,click_ms=0.25):
        rng=np.random.default_rng(seed)
        D=self.table(o,vel)-self.cal[None,:]
        tot=10*np.log10((10**(D/10)).sum(1)); end=np.where(tot>tot.max()-floor_db)[0][-1]+1
        n=min(int(maxdur*SR),end*self.hop)
        G=10**(D[:end+2]/20)  # frames x bands amplitude
        fi=np.arange(n)/self.hop
        # events
        ev=[]; t=0.0
        if lam>0:
            while True:
                t+=rng.exponential(1/lam)
                if t*SR>=n: break
                ev.append(int(t*SR))
        bounds=[0]+ev+[n]
        ph=rng.uniform(0,2*np.pi,len(self.f)); out=np.zeros(n,np.float32)
        q=self.qvec(o,vel)[self.bands]; cq=np.sqrt(1-q).astype(np.float32)[:,None]; nq=np.sqrt(q).astype(np.float32)[:,None]
        if q.max()>0:
            from noisecal import band_noise
            Nz=band_noise(n,rng)[self.bands].astype(np.float32)
        w=2*np.pi*self.f/SR
        CH=4096
        for a,b in zip(bounds[:-1],bounds[1:]):
            for c in range(a,b,CH):
                d=min(b,c+CH); nn=np.arange(c,d)
                X=np.sin(w[:,None]*nn[None,:]+ph[:,None]).astype(np.float32)*self.amp[:,None].astype(np.float32)
                B=np.add.reduceat(X,self.starts,axis=0)  # bands x L
                g=np.empty((len(self.bands),d-c),np.float32)
                for k,bb in enumerate(self.bands): g[k]=np.interp(fi[c:d],np.arange(len(G)),G[:,bb])
                if q.max()>0: B=cq*B+nq*Nz[:,c:d]
                out[c:d]=(B*g).sum(0)
            if b<n:  # contact: random phase kicks, i.e. energy reshuffled between modes
                ph=ph+s*np.pi*rng.standard_normal(len(ph))
        if click_db is not None:  # stick impact: a ~1 ms broadband pulse shaped like the first frame
            from noisecal import band_noise
            m=int(8*click_ms*SR/1000); nn=np.arange(m); a=click_ms*SR/1000
            env=(nn/a)*np.exp(1-nn/a)
            Zc=band_noise(max(m,4096),rng)[self.bands][:,:m]
            click=(G[0][self.bands][:,None]*Zc).sum(0)*env*10**(click_db/20)
            r=min(n,int(.0003*SR)); out[:r]*=np.linspace(0,1,r).astype(np.float32)
            out[:m]+=click[:n].astype(np.float32)
        return out
def rough(x):
    from build import NWIN
    E,t=band_env(x,240,NWIN); tot=10*np.log10((10**(E/10)).sum(1)); pk=tot.max()
    i=np.where(tot>pk-30)[0]; a=int(.03/t[1]); b=max(a+10,i[-1])
    seg=tot[a:b]; tr=np.polyval(np.polyfit(np.arange(len(seg)),seg,3),np.arange(len(seg)))
    return np.std(seg-tr)
