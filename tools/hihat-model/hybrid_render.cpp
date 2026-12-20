// Renders one hybrid hi-hat hit with the app engine, for check_hybrid.py:
//   c++ -O2 -std=c++17 -I app/src/main/cpp tools/hihat-model/hybrid_render.cpp app/src/main/cpp/HybridHat.cpp \
//       app/src/main/cpp/fftconvolver/AudioFFT.cpp -o hybrid_render
#include "HybridHat.h"
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <vector>
#include <chrono>
// hrend model.hyb kitdir openness vel seconds out.raw [rate] (float32 stereo interleaved)
int main(int c,char**v){std::ifstream in(v[1],std::ios::binary);
std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)),std::istreambuf_iterator<char>());std::string e;
auto m=HybridHatModel::load(d.data(),d.size(),e); if(!m){printf("load: %s\n",e.c_str());return 1;}
auto t0=std::chrono::steady_clock::now();
if(!m->loadAudio(v[2],e)){printf("audio: %s\n",e.c_str());return 1;}
auto t1=std::chrono::steady_clock::now();
int sr=c>7?atoi(v[7]):48000;HybridHat h;h.setModel(m.get());if(c>8)h.setFixedTake(atoi(v[8]));
int n=int(atof(v[5])*sr);std::vector<float>l(n),r(n);h.hit(atof(v[3]),atoi(v[4]),0.04f);
auto t2=std::chrono::steady_clock::now();
for(int i=0;i<n;i+=192)h.render(l.data()+i,r.data()+i,std::min(192,n-i),sr);
auto t3=std::chrono::steady_clock::now();
fprintf(stderr,"audio load %.0f ms, render %.2f%% of real time\n",std::chrono::duration<double,std::milli>(t1-t0).count(),100*std::chrono::duration<double>(t3-t2).count()/atof(v[5]));
std::vector<float> o(2*n);for(int i=0;i<n;i++){o[2*i]=l[i];o[2*i+1]=r[i];}
FILE*f=fopen(v[6],"wb");fwrite(o.data(),4,o.size(),f);fclose(f);}
