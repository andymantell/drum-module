# Writes the app's hi-hat model file (app/src/main/assets/hats/<name>.hat).
# Run after noisecal.py (which writes WORK/noiseq.pkl):
#   HH_SAMPLES=<kit's hi-hat sample folder> python export.py <out.hat>
# Other kits: HH_LEVELS=Tight,Closed,... names the openings (closed first), and
# HH_GAIN_DB=15 when the takes come from render_kit.py (already at playing level).
# File layout (little-endian), read by app/src/main/cpp/SynthHat.cpp:
#   "DMHH" u32 version=1
#   u32 sampleRate, hop, nLevels, nDyn, nBands, nFrames, nModes
#   f32 edges[nBands+1]
#   f32 freq[nModes], f32 amp[nModes], u16 band[nModes]
#   f32 noiseShare[nLevels][nDyn][nBands]
#   f32 base, f32 step
#   u8  env[nLevels][nDyn][nFrames][nBands]   band amplitude in dB = base + step * value
#   (version 2) f32 clickDb[nLevels][nDyn][nBands]   stick-attack band amplitude, dB (click.py)
# Levels run closed (0) -> open (nLevels-1); dyn 0 = soft, 1 = hard.
import sys,os,pickle,struct; sys.path.insert(0,__import__('os').path.dirname(__file__))
from synth import *
from build import build
M=build(); H=HatModel(M)
pickle.dump(H.cal,open(WORK+'/cal.pkl','wb'))  # for loo2/loo3/demos
Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']
levels=sorted({k[0] for k in M['tab']}); dyns=['P','F']
nb=len(EDGES)-1; nf=M['tab'][(levels[0],'F')].shape[0]
from warp import warp_blend
from click import click_db
SUB=int(os.environ.get('HH_SUBSTEPS','4'))     # in-between openings baked per recorded pair
GAIN=float(os.environ.get('HH_GAIN_DB','0'))   # level offset (the app plays the hat at -15 dB)
R=np.array([[M['tab'][(l,d)]-H.cal[None,:] for d in dyns] for l in levels])  # recorded: L x D x F x B
RQ=np.array([[Q[(l,d)] for d in dyns] for l in levels])
RC=np.array([[click_db(LEVELS[l],d,10**(R[li,di,0]/20)) for di,d in enumerate(dyns)] for li,l in enumerate(levels)])
A=[];AQ=[];CD=[]
for i in range(len(levels)-1):
    for s_ in range(SUB):
        w=s_/SUB
        # between two recordings the curves are blended by decay time (warp.py), so
        # the app's plain dB blend between these close neighbours stays accurate
        A.append([R[i,d] if s_==0 else warp_blend(R[i,d],R[i+1,d],w) for d in range(2)])
        AQ.append((1-w)*RQ[i]+w*RQ[i+1]); CD.append((1-w)*RC[i]+w*RC[i+1])
A.append(R[-1]); AQ.append(RQ[-1]); CD.append(RC[-1])
A=np.array(A)+GAIN; AQ=np.array(AQ); CD=np.array(CD)+GAIN
step=0.5; top=float(A.max()); base=top-255*step
U=np.clip(np.round((A-base)/step),0,255).astype(np.uint8)
order=np.argsort(M['f'])
with open(sys.argv[1],'wb') as f:
    f.write(b'DMHH'); f.write(struct.pack('<I',2))
    f.write(struct.pack('<7I',SR,M['hop'],len(A),2,nb,nf,len(order)))
    f.write(EDGES.astype('<f4').tobytes())
    f.write(M['f'][order].astype('<f4').tobytes()); f.write(M['amp'][order].astype('<f4').tobytes())
    f.write(M['band'][order].astype('<u2').tobytes())
    f.write(AQ.astype('<f4').tobytes())
    f.write(struct.pack('<2f',base,step)); f.write(U.tobytes())
    f.write(CD.astype('<f4').tobytes())
print('recorded openings',len(levels),'stored',len(A),'frames',nf,'modes',len(order),'dB range %.1f..%.1f'%(base,top),'clipped low %.1f%%'%(100*np.mean(A<base)))
