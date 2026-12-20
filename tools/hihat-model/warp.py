# Blend two openings' level-over-time tables by decay TIME, not by level: for each
# band, the time taken to fall x dB is interpolated (log) between the two openings.
# Blending levels in dB makes an in-between hat die far too early when the two
# recordings are far apart (one dead, one still ringing); this does not.
import sys; sys.path.insert(0,__import__('os').path.dirname(__file__))
from common import *
X=np.arange(0,90.01,0.5)
_cache={}
def decomp(D):
    k=id(D)
    if k not in _cache: _cache[k]=(D,_decomp(D))
    return _cache[k][1]
def _decomp(D):
    """per band: peak frame/level, time (frames) to fall x dB (running min), residual above running min"""
    n,B=D.shape; pk=D[:40].argmax(0); out=[]
    for b in range(B):
        d=D[pk[b]:,b]; m=np.minimum.accumulate(d); drop=d[0]-m
        t=np.array([np.argmax(drop>=x) if (drop>=x).any() else len(d)*(1+ (x-drop.max())/10) for x in X],float)
        out.append((pk[b],d[0],t,d-m))
    return out
def warp_blend(DA,DB,w):
    n,B=DA.shape; A=decomp(DA); Bd=decomp(DB); out=(1-w)*DA+w*DB
    for b in range(B):
        (pa,la,ta,ra),(pb,lb,tb,rb)=A[b],Bd[b]
        p=int(round((1-w)*pa+w*pb)); lvl=(1-w)*la+w*lb
        t=np.exp((1-w)*np.log(ta+1)+w*np.log(tb+1))-1; t=np.maximum.accumulate(t)
        fr=np.arange(n-p); x=np.interp(fr,t,X,right=90)
        k=min(len(ra),len(rb),n-p); r=np.zeros(n-p); r[:k]=(1-w)*ra[:k]+w*rb[:k]
        out[p:,b]=lvl-x+r*(x<89)
    return np.maximum(out,out.max()-90)
