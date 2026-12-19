import glob, numpy as np, soundfile as sf
LEVELS=['Closed','SemiOpen1','SemiOpen2','SemiOpen3','SemiOpen4','SemiOpen5','SemiOpen6','SemiOpen7','Open']
import os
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
def band_env(x,hop=240,n=2048):
    # returns frames x bands energy (dB), frame times
    w=np.hanning(n); pad=np.concatenate([x,np.zeros(n)])
    nf=(len(x))//hop
    fr=np.fft.rfftfreq(n,1/SR)
    idx=[(fr>=EDGES[i])&(fr<EDGES[i+1]) for i in range(len(EDGES)-1)]
    E=np.zeros((nf,len(idx)))
    for t in range(nf):
        s=np.abs(np.fft.rfft(pad[t*hop:t*hop+n]*w))**2
        E[t]=[s[m].sum() for m in idx]
    return 10*np.log10(E+1e-12), np.arange(nf)*hop/SR
