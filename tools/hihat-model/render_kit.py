# Records a kit's hi-hat as the app plays it, for kits whose hi-hat is spread over
# several mics and files: plays every opening, soft and hard, through sfizz's
# offline renderer and writes one WAV per hit, named like Salamander's files so
# the other tools read them unchanged.
#   python render_kit.py <sfizz_render> <kit.sfz> <outdir> name:key:cc4 [name:key:cc4 ...]
# Openings are given closed first. Notes are held until just before the next hit, so a
# kit that damps its hat on note-off still gives the full ring. Each is hit TAKES times at SOFT and HARD velocity.
# The level is divided by (velocity/127)^2, which the app's hat applies itself.
import sys,os,struct,subprocess,numpy as np,soundfile as sf
SOFT,HARD,TAKES,GAP,SR=33,97,5,8.0,48000
VELS={'P':[int(v) for v in os.environ['HH_SOFT'].split(',')] if os.environ.get('HH_SOFT') else [SOFT]*TAKES,
      'F':[int(v) for v in os.environ['HH_HARD'].split(',')] if os.environ.get('HH_HARD') else [HARD]*TAKES}
def vlq(n):
    b=[n&0x7F]; n>>=7
    while n: b.append((n&0x7F)|0x80); n>>=7
    return bytes(reversed(b))
def midi(events,path):   # events: (seconds, bytes), 960 ticks per second at 120 bpm
    ev=sorted(events,key=lambda e:e[0]); out=b''; last=0
    for t,m in ev:
        k=int(round(t*960)); out+=vlq(k-last)+m; last=k
    out+=vlq(960)+b'\xff\x2f\x00'
    open(path,'wb').write(b'MThd'+struct.pack('>IHHH',6,0,1,480)+b'MTrk'+struct.pack('>I',len(out))+out)
render,sfz,out=sys.argv[1:4]; specs=[a.split(':') for a in sys.argv[4:]]
os.makedirs(out,exist_ok=True); ev=[]; hits=[]; t=1.0
for name,key,cc in specs:
    for dyn in 'PF':
        for n,vel in enumerate(VELS[dyn]):
            if cc!='-': ev.append((t-0.35,bytes([0xB0,4,int(cc)])))
            ev+=[(t,bytes([0x90,int(key),vel])),(t+GAP-0.3,bytes([0x80,int(key),0]))]
            hits.append((t,name,dyn,n+1,vel)); t+=GAP
midi(ev,out+'/hits.mid')
subprocess.run([render,'--sfz',sfz,'--midi',out+'/hits.mid','--wav',out+'/hits.wav','-s',str(SR),'--use-eot'],check=True,stdout=subprocess.DEVNULL)
x,sr=sf.read(out+'/hits.wav'); assert sr==SR
x=np.pad(x,((0,max(0,int((t+1)*SR)-len(x))),(0,0)))
for t0,name,dyn,n,vel in hits:
    seg=x[int((t0-0.02)*SR):int((t0+GAP-0.4)*SR)]*(127.0/vel)**2
    e=np.abs(seg).max(1); last=np.flatnonzero(e>e.max()*10**(-80/20))
    seg=seg[:min(len(seg),(last[-1] if len(last) else 0)+2400)]
    sf.write(f'{out}/hihat{name}_OH_{dyn}_{n}.wav',seg,SR,subtype='PCM_24')
    print(name,dyn,n,'peak %.3f  %.2f s'%(np.abs(seg).max(),len(seg)/SR))
os.remove(out+'/hits.wav')
# sfizz streams long samples from disk; a take whose file was not ready in time
# plays only its preloaded start. Drop those (much shorter than their siblings).
import glob,collections
G=collections.defaultdict(list)
for f in glob.glob(out+'/hihat*_OH_*_*.wav'): G[f.rsplit('_',1)[0]].append(f)
for k,fs in G.items():
    d={f:sf.info(f).duration for f in fs}; med=np.median(list(d.values()))
    keep=sorted([f for f in fs if d[f]>=0.6*med],key=lambda f:int(f.rsplit('_',1)[1][:-4]))
    for f in fs:
        if f not in keep: os.remove(f); print('dropped',os.path.basename(f),'%.2f s (others %.2f s)'%(d[f],med))
    for i,f in enumerate(keep): os.rename(f,f'{k}_tmp{i+1}.wav')
    for i in range(len(keep)): os.rename(f'{k}_tmp{i+1}.wav',f'{k}_{i+1}.wav')
