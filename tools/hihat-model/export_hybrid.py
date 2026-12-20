# Writes the app's hybrid hi-hat file (app/src/main/assets/hats/<name>.hyb), read by
# app/src/main/cpp/HybridHat.cpp. The hybrid plays the kit's own hi-hat recordings and
# reshapes them to the model's level-over-time curves (hybrid.py is the reference).
#   HH_SAMPLES=<folder of the takes> python export_hybrid.py <out.hyb> <path prefix in the kit>
# e.g. prefix "OH/" when the kit's .sfz sits next to the OH folder.
# Layout (little-endian):
#   "DMHY" u32 version=1
#   u32 sampleRate, hop, nLevels, sub, nBands, nFrames, nTakes
#       levels 0, sub, 2*sub, ... are recorded openings; the others are time-blended
#   f32 edges[nBands+1]
#   f32 base, step                       dB (power) = base + step * value, for all u8 below
#   u8  target[nLevels][2][nFrames][nBands]     dyn 0 = soft, 1 = hard
#   per take: u32 level, dyn, start (samples to skip in the file), frames, nameLen
#             name (path relative to the .sfz, '/' separators)
#             u8 env[frames][nBands]    the take's own band levels (hybrid.take_env)
import sys,os,struct; sys.path.insert(0,os.path.dirname(__file__))
from hybrid import *
from build import build
SUB=4; MAXTAKES=int(os.environ.get('HH_TAKES','4')); PADF=16
out,prefix=sys.argv[1],sys.argv[2]
M=build(); hop=M['hop']; levels=sorted({k[0] for k in M['tab']}); dyns=['P','F']
nb=len(EDGES)-1; nf=M['tab'][(levels[0],'F')].shape[0]
T=[]
for i in range(len(levels)-1):
    for s in range(SUB):
        T.append([M['tab'][(levels[i],d)] if s==0 else warp_blend(M['tab'][(levels[i],d)],M['tab'][(levels[i+1],d)],s/SUB) for d in dyns])
T.append([M['tab'][(levels[-1],d)] for d in dyns]); T=np.array(T)
step=0.5; top=float(T.max())+3; base=top-255*step
q=lambda D:np.clip(np.round((D-base)/step),0,255).astype(np.uint8)
takes=[]
for li,l in enumerate(levels):
    for di,d in enumerate(dyns):
        for f in files(LEVELS[l],d)[:MAXTAKES]:
            x=load(f,mono=False); x=x if x.ndim>1 else x[:,None]
            start=max(0,onset(x.mean(1))-48); x=x[start:]
            E=take_env(np.concatenate([x.mean(1),np.zeros(PADF*hop)]),hop)[:nf]
            takes.append((li*SUB,di,start,prefix+os.path.basename(f),E))
with open(out,'wb') as f:
    f.write(b'DMHY'); f.write(struct.pack('<8I',1,SR,hop,len(T),SUB,nb,nf,len(takes)))
    f.write(EDGES.astype('<f4').tobytes()); f.write(struct.pack('<2f',base,step)); f.write(q(T).tobytes())
    for lv,dy,start,name,E in takes:
        nm=name.encode(); f.write(struct.pack('<5I',lv,dy,start,len(E),len(nm))); f.write(nm); f.write(q(E).tobytes())
print('levels',len(T),'takes',len(takes),'dB range %.1f..%.1f'%(base,top),'seconds of audio %.0f'%(sum(len(t[4]) for t in takes)*hop/SR),'file MB %.1f'%(os.path.getsize(out)/1e6))
