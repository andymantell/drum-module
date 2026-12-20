import glob, numpy as np, soundfile as sf
LEVELS=['Closed','SemiOpen1','SemiOpen2','SemiOpen3','SemiOpen4','SemiOpen5','SemiOpen6','SemiOpen7','Open']
import os
if os.environ.get('HH_LEVELS'): LEVELS=os.environ['HH_LEVELS'].split(',')  # another kit's openings, closed first
WORK=os.environ.get('HH_WORK','/tmp/hh')  # scratch folder for intermediate files
os.makedirs(WORK,exist_ok=True)
ROOT=os.environ.get('HH_SAMPLES','/tmp/sal/dl/OH')  # Salamander's OH folder
SR=48000
def files(level,dyn='F'):
    fs=glob.glob(f'{ROOT}/hihat{level}_OH_{dyn}_*.wav')
    return sorted(fs,key=lambda f:int(f.rsplit('_',1)[1].split('.')[0] or 0))
def load(f,mono=True):
    x,sr=sf.read(f); assert sr==SR
    return x.mean(1) if (mono and x.ndim>1) else x
def onset(x,th=0.05):
    a=np.abs(x); return int(np.argmax(a>th*a.max()))
# band edges: log spaced 200 Hz..22 kHz, 32 bands
EDGES=np.r_[150,450,800,np.geomspace(1200,22000,30)]
def band_env(x,hop=240,n=2048,hf_n=256,hf_from=3000.0):
    """Each band's energy (dB) every hop samples, frames x bands. Windows are
    centred on the frame time. Bands from hf_from up use a short window (hf_n)
    so a hit's fast top-end decay isn't smeared; lower bands use n."""
    nf=len(x)//hop
    E=np.zeros((nf,len(EDGES)-1))
    for N,sel in [(n,EDGES[1:]<=hf_from),(hf_n,EDGES[1:]>hf_from)]:
        if not sel.any(): continue
        w=np.hanning(N); pad=np.concatenate([np.zeros(N//2),x,np.zeros(N)])
        fr=np.fft.rfftfreq(N,1/SR)
        bands=np.flatnonzero(sel)
        idx=[(fr>=EDGES[b])&(fr<EDGES[b+1]) for b in bands]
        for t in range(nf):
            s_=np.abs(np.fft.rfft(pad[t*hop:t*hop+N]*w))**2
            E[t,bands]=[s_[m].sum()/N for m in idx]
    return 10*np.log10(E+1e-12), np.arange(nf)*hop/SR
