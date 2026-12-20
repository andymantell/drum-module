# Hybrid hi-hat (offline reference): play the nearest real recording at or above
# the pedal's openness (the longer ring), and reshape it band by band over time so
# each band follows the model's curve for the exact pedal position:
#   gain(t, band) = target(o, t, band) - source_level(t, band)   [dB]
# The take keeps its own texture, attack, stereo and take-to-take differences.
import sys,pickle; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
from warp import warp_blend
MAXBOOST=6.0    # dB: never lift a band much (would raise the sample's noise floor)
MAXCUT=-60.0
def tables(M,o,vel,dyn_tabs=('P','F')):
    L=sorted({k[0] for k in M['tab']}); o=float(np.clip(o,L[0],L[-1]))
    j=min(np.searchsorted(L,o,side='right')-1,len(L)-2); w=(o-L[j])/(L[j+1]-L[j])
    T=lambda d:warp_blend(M['tab'][(L[j],d)],M['tab'][(L[j+1],d)],w) if 0<w<1 else M['tab'][(L[j+round(w)],d)]
    v=np.clip(vel,0,1); return (1-v)*T('P')+v*T('F')
def stft_gain(x,G,hop=240,n=1024):
    """x: (len,ch). G: frames x bands, linear gain at frame times (hop). Overlap-add,
    Hann window on the way in and out, windows centred every n/4 samples from -n/4
    (so the sum of squared windows is 1.5 everywhere). Per-bin gains are interpolated
    from the band centres (dB over log frequency). The app does exactly this
    (app/src/main/cpp/HybridHat.cpp)."""
    w=0.5-0.5*np.cos(2*np.pi*np.arange(n)/n); ch=x.shape[1]; L=len(x); h=n//4
    pad=np.concatenate([np.zeros((n,ch)),x,np.zeros((n,ch))]); out=np.zeros_like(pad)
    fr=np.fft.rfftfreq(n,1/SR); cen=np.sqrt(EDGES[:-1]*EDGES[1:])
    lf=np.log(np.maximum(fr,1.0)); lc=np.log(cen)
    for c in range(-h,L+n//2,h):          # c: window centre, in samples of x
        t=max(c,0)/hop; k=min(int(t),len(G)-2); a=min(t-k,1.0)
        g=(1-a)*G[k]+a*G[k+1]
        gdb=20*np.log10(np.maximum(g,1e-6))
        gb=10**(np.interp(lf,lc,gdb)/20)
        s=c-n//2+n
        seg=pad[s:s+n]*w[:,None]
        out[s:s+n]+=np.fft.irfft(np.fft.rfft(seg,axis=0)*gb[:,None],n,axis=0)*w[:,None]
    return out[n:n+L]/1.5
def take_env(x,hop,early=8,k=8):
    """The take's own band levels (dB), as the tables measure them: exact for the
    first frames (the stick attack), then a running mean so the reshaping follows
    the take's decay and leaves its moment-to-moment shimmer alone."""
    from build import NWIN
    E,_=band_env(x,hop,NWIN); P=10**(E/10)
    c=np.cumsum(np.r_[np.zeros((1,P.shape[1])),P],0); n=len(P); out=P.copy()
    for i in range(early,n):
        h=min(k,i-early+1); a=max(0,i-h); b=min(n,i+h+1); out[i]=(c[b]-c[a])/(b-a)
    return 10*np.log10(out+1e-12)
def _take(lv,dyn,take,maxdur):
    fs=files(LEVELS[lv],dyn); x=load(fs[take%len(fs)],mono=False); x=x if x.ndim>1 else x[:,None]
    x=x[max(0,onset(x.mean(1))-48):]
    return x[:int(maxdur*SR)] if maxdur else x
def render(M,o,vel,take,levels_avail=None,dyn=None,maxdur=None):
    """Both recordings either side of the pedal position are reshaped to the same
    target and mixed by distance, so the source never switches abruptly. Where the
    shorter (more closed) take cannot reach the target (it has died away), the
    longer one makes up the difference."""
    L=levels_avail or sorted({k[0] for k in M['tab']}); o=float(np.clip(o,L[0],L[-1]))
    j=min(np.searchsorted(L,o,side='right')-1,len(L)-2); w=(o-L[j])/(L[j+1]-L[j])
    dyn=dyn or ('F' if vel>=0.5 else 'P'); T=tables(M,o,vel); hop=M['hop']
    xu=_take(L[j+1],dyn,take,maxdur); n=min(len(T),len(xu)//hop)
    Su=take_env(xu.mean(1),hop)[:n]
    if w>=1-1e-6:
        return stft_gain(xu,10**(np.clip(T[:n]-Su,MAXCUT,MAXBOOST)/20),hop)
    xl=_take(L[j],dyn,take,maxdur)
    xl=np.pad(xl,((0,max(0,len(xu)-len(xl))),(0,0)))[:len(xu)]
    Sl=take_env(xl.mean(1),hop)[:n]
    want=T[:n]-Sl; got=np.clip(want,MAXCUT,MAXBOOST)
    a=10**((got-want)/10)                    # share of its target power the lower take reaches
    gl=np.sqrt(1-w)*10**(got/20)
    gu=10**(np.clip(T[:n]-Su,MAXCUT,MAXBOOST)/20)*np.sqrt(1-(1-w)*np.minimum(a,1))
    return stft_gain(xl,gl,hop)+stft_gain(xu,gu,hop)
