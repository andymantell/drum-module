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
def source_level(M,o,levels_avail):
    # nearest recorded opening at or above o (more open = longer ring)
    up=[l for l in levels_avail if l>=o-1e-6]
    return min(up) if up else max(levels_avail)
def stft_gain(x,G,hop=240,n=1024):
    """x: (len,ch). G: frames x bands, linear gain at frame times (hop). Overlap-add
    with per-bin gains interpolated from band centres (log frequency)."""
    w=np.hanning(n+1)[:-1]; ch=x.shape[1]; L=len(x)
    pad=np.concatenate([np.zeros((n//2,ch)),x,np.zeros((n,ch))])
    out=np.zeros_like(pad); norm=np.zeros(len(pad))
    fr=np.fft.rfftfreq(n,1/SR); cen=np.sqrt(EDGES[:-1]*EDGES[1:])
    lf=np.log(np.maximum(fr,1.0)); lc=np.log(cen)
    hop2=n//4
    for s in range(0,L+n//2,hop2):
        t=(s)/hop  # frame index of this window's centre time (centre at s in x)
        k=min(int(t),len(G)-2); a=t-k
        if k<0: k,a=0,0.0
        g=(1-a)*G[k]+a*G[k+1]
        gdb=20*np.log10(np.maximum(g,1e-6))
        gb=10**(np.interp(lf,lc,gdb)/20)
        seg=pad[s:s+n]*w[:,None]
        Y=np.fft.irfft(np.fft.rfft(seg,axis=0)*gb[:,None],n,axis=0)
        out[s:s+n]+=Y*w[:,None]; norm[s:s+n]+=w**2
    out=out/np.maximum(norm,1e-9)[:,None]
    return out[n//2:n//2+L]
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
def render(M,o,vel,take,levels_avail=None,dyn=None,maxdur=None):
    levels_avail=levels_avail or sorted({k[0] for k in M['tab']})
    src=source_level(M,o,levels_avail)
    dyn=dyn or ('F' if vel>=0.5 else 'P')
    fs=files(LEVELS[src],dyn); f=fs[take%len(fs)]
    x=load(f,mono=False); x=x if x.ndim>1 else x[:,None]
    o0=onset(x.mean(1)); x=x[max(0,o0-48):]
    if maxdur: x=x[:int(maxdur*SR)]
    T=tables(M,o,vel); S=take_env(x.mean(1),M['hop'])
    n=min(len(T),len(S))
    gdb=np.clip(T[:n]-S[:n],MAXCUT,MAXBOOST)
    y=stft_gain(x,10**(gdb/20),M['hop'])
    return y
