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
#   version 2 (HH_RECORD set) has nTakes = 0 and instead, after the tables:
#       f32 trimDb, f32 maxSeconds, u32 nOpenings (the recorded openings), then per opening
#       u32 key, u32 cc4 (0xFFFFFFFF = none), u32 nSoft, u32 nHard, u8 velocities[nSoft+nHard]
#     The app records the takes itself by playing the loaded kit (HatRecorder.h):
#       HH_RECORD="42:127 46:115 ..." (key:cc4 per opening as the INSTALLED kit maps them,
#       closed first, '-' = no pedal), HH_SOFT / HH_HARD velocity lists (default 33 x4, 97 x4).
#   per take: u32 level, dyn, start (samples to skip in the file), frames, nameLen
#             name (path relative to the .sfz, '/' separators)
#             u8 env[frames][nBands]    the take's own band levels (hybrid.take_env)
import sys,os,struct; sys.path.insert(0,os.path.dirname(__file__))
from hybrid import *
from build import build
SUB=4; MAXTAKES=int(os.environ.get('HH_TAKES','4')); PADF=16
out=sys.argv[1]; prefix=sys.argv[2] if len(sys.argv)>2 else ''; REC=os.environ.get('HH_RECORD')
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
for li,l in enumerate(levels if not REC else []):
    for di,d in enumerate(dyns):
        for f in files(LEVELS[l],d)[:MAXTAKES]:
            x=load(f,mono=False); x=x if x.ndim>1 else x[:,None]
            start=max(0,onset(x.mean(1))-48); x=x[start:]
            E=take_env(np.concatenate([x.mean(1),np.zeros(PADF*hop)]),hop)[:nf]
            takes.append((li*SUB,di,start,prefix+os.path.basename(f),E))
with open(out,'wb') as f:
    f.write(b'DMHY'); f.write(struct.pack('<8I',2 if REC else 1,SR,hop,len(T),SUB,nb,nf,len(takes)))
    f.write(EDGES.astype('<f4').tobytes()); f.write(struct.pack('<2f',base,step)); f.write(q(T).tobytes())
    for lv,dy,start,name,E in takes:
        nm=name.encode(); f.write(struct.pack('<5I',lv,dy,start,len(E),len(nm))); f.write(nm); f.write(q(E).tobytes())
    if REC:
        ops=[o.split(':') for o in REC.split()]; assert len(ops)==len(levels),'one key:cc4 per opening'
        soft=[int(v) for v in os.environ.get('HH_SOFT','33,33,33,33').split(',')]
        hard=[int(v) for v in os.environ.get('HH_HARD','97,97,97,97').split(',')]
        f.write(struct.pack('<2fI',0.0,8.0,len(ops)))
        for key,cc in ops:
            f.write(struct.pack('<4I',int(key),0xFFFFFFFF if cc=='-' else int(cc),len(soft),len(hard))); f.write(bytes(soft+hard))
print('levels',len(T),'takes',len(takes),'dB range %.1f..%.1f'%(base,top),'seconds of audio %.0f'%(sum(len(t[4]) for t in takes)*hop/SR),'file MB %.1f'%(os.path.getsize(out)/1e6))
