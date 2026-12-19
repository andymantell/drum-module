# Writes the app's hi-hat model file (app/src/main/assets/hats/<name>.hat).
# Run after noisecal.py (which writes WORK/noiseq.pkl):
#   HH_SAMPLES=<kit's hi-hat sample folder> python export.py <out.hat>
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
import sys,pickle,struct; sys.path.insert(0,__import__('os').path.dirname(__file__))
from synth import *
from build import build
M=build(); H=HatModel(M)
pickle.dump(H.cal,open(WORK+'/cal.pkl','wb'))  # for loo2/loo3/demos
Q=pickle.load(open(WORK+'/noiseq.pkl','rb'))['Q']
levels=sorted({k[0] for k in M['tab']}); dyns=['P','F']
nb=len(EDGES)-1; nf=M['tab'][(levels[0],'F')].shape[0]
A=np.array([[M['tab'][(l,d)]-H.cal[None,:] for d in dyns] for l in levels])  # L x D x F x B
step=0.5; top=float(A.max()); base=top-255*step
U=np.clip(np.round((A-base)/step),0,255).astype(np.uint8)
order=np.argsort(M['f'])
with open(sys.argv[1],'wb') as f:
    f.write(b'DMHH'); f.write(struct.pack('<I',2))
    f.write(struct.pack('<7I',SR,M['hop'],len(levels),2,nb,nf,len(order)))
    f.write(EDGES.astype('<f4').tobytes())
    f.write(M['f'][order].astype('<f4').tobytes()); f.write(M['amp'][order].astype('<f4').tobytes())
    f.write(M['band'][order].astype('<u2').tobytes())
    f.write(np.array([[Q[(l,d)] for d in dyns] for l in levels]).astype('<f4').tobytes())
    f.write(struct.pack('<2f',base,step)); f.write(U.tobytes())
    from click import click_db
    CD=np.array([[click_db(LEVELS[l],d,10**(A[li,di,0]/20)) for di,d in enumerate(dyns)] for li,l in enumerate(levels)])
    f.write(CD.astype('<f4').tobytes())
    print('click dB (hard, closed/half/open, bands 0,8,16,24,31):',[CD[i,1,[0,8,16,24,31]].round(1).tolist() for i in (0,len(levels)//2,len(levels)-1)])
print('levels',len(levels),'frames',nf,'modes',len(order),'dB range %.1f..%.1f'%(base,top),'clipped low %.1f%%'%(100*np.mean(A<base)))
