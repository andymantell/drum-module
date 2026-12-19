# The stick attack: per opening and dynamic, each band's level in the first 4 ms
# of the real hits, minus what the ringing body already gives there. The app plays
# it as band-limited noise under a short pulse (x e^(1-x), peak at CLICK_A).
import sys; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
CLICK_A=0.00025*SR           # pulse peak, samples (must match SynthHat.cpp)
CLICK_LEN=int(8*CLICK_A)
PRE=10                       # samples before the detected onset
def pulse():
    x=np.arange(CLICK_LEN)/CLICK_A; return x*np.exp(1-x)
def band_energy(seg):
    n=4096; X=np.fft.rfft(seg,n); fr=np.fft.rfftfreq(n,1/SR); P=2*np.abs(X)**2/n
    return np.array([P[(fr>=EDGES[b])&(fr<EDGES[b+1])].sum() for b in range(len(EDGES)-1)])
def click_db(level,dyn,G0):
    # G0: body band amplitudes at frame 0 (linear, unit-power loops)
    Es=[]
    for f in files(level,dyn):
        x=load(f); o=onset(x); seg=x[max(0,o-PRE):max(0,o-PRE)+CLICK_LEN]
        Es.append(band_energy(seg))
    E=np.mean(Es,0)
    body=G0**2*CLICK_LEN*float(__import__('os').environ.get('HH_CLICK_BODY','0.3'))
    Ec=np.maximum(E-body,0.05*E)
    g=np.sqrt(Ec/np.sum(pulse()**2))
    db=20*np.log10(g+1e-12)
    # A 2 ms window can't place energy below ~2 kHz; the stick's thud there is
    # left to the body.
    db[EDGES[1:]<=2000]=-200.0
    # The pulse spreads the tick over ~2 ms; the real one is sharper, so its
    # peak needs more level for the same brightness (tuned on Salamander's
    # first 2 ms, top vs low band ratio).
    db+=float(__import__('os').environ.get('HH_CLICK_BOOST','3'))
    return db
