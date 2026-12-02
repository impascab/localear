#version 300 es
precision highp float;
precision highp int;
uniform vec2 R;          // resolution of the pass
uniform float T;         // time (s)
uniform sampler2D P;     // previous frame / composite source
uniform float B,M,H,K,S,HT,BEAT; // bass, mid, high, kick, snare, hat, beat count
uniform vec4 EV;         // x: time in bar (s), y: bar index, z: phrase index, w: breakdown riser
uniform float W[64];
uniform float SP[16];
uniform vec4 AX;         // x: busy 0..1, y: smooth energy, z: big moment (drop), w: integrated activity
uniform vec4 AY;         // x: smoothed bass, y: smoothed highs, z: seconds into phrase, w: busy flag
uniform vec4 CA, CB;     // JS camera: CA = position + roll, CB = target + extra
uniform float MC;        // music clock
uniform vec4 GX, GY;     // integrated state (see exState): GX=(A,Sw,Fl,F) GY=(s,g,c,w)
uniform vec4 GZ;         // Retro Snow Globe: (light chase phase, fireplace glow, candle glow, light energy)
uniform vec4 XM;         // Retro Snow Globe: x = music presence 0..1 (ChristmasLogic / exState P), y = lanterns, z = night warmth, w = door wreath
uniform vec4 XN;         // Retro Snow Globe switch-on levels: star, tree lights, roof lights, house windows
uniform vec4 XQ;         // Retro Snow Globe: bass thump, highs, colour mood (0 warm white .. 1 colours), light level
uniform vec4 XT;         // Retro Snow Globe: bass balance, treble balance, tone (0 warm .. 1 crisp), volume (pre-gain)
uniform vec4 XS;         // Retro Snow Globe: shooting-star age (99 none), its direction seed, snowman hat bob, owl (signed)
uniform vec4 XPA, XPB, XSA, XSB;   // Retro Snow Globe chimney puffs (slot n%8): ages (s, 99 = none), strengths 0..1
uniform sampler2D NZ;    // 256x256 random value texture (unit 2)
uniform sampler2D T0,T1,T2,T3,T4,T5,T6,T7;   // per-mode CC0 texture maps (units 3..10), see src/CREDITS.md
#ifdef VERT
out vec4 o;
#else
layout(location=0) out vec4 o;   // (explicit location: modes may add outputs 1.. in multi-output layer passes)
#endif
#define PI 3.14159265
#define TAU 6.2831853
float h11(float p){p=fract(p*.1031);p*=p+33.33;p*=p+p;return fract(p);}
float h21(vec2 p){vec3 q=fract(vec3(p.xyx)*.1031);q+=dot(q,q.yzx+33.33);return fract((q.x+q.y)*q.z);}
vec2 h22(vec2 p){vec3 q=fract(vec3(p.xyx)*vec3(.1031,.1030,.0973));q+=dot(q,q.yzx+33.33);return fract((q.xx+q.yz)*q.zy);}
float h31(vec3 p){p=fract(p*.1031);p+=dot(p,p.zyx+31.32);return fract((p.x+p.y)*p.z);}
vec3 h33(vec3 p){p=fract(p*vec3(.1031,.1030,.0973));p+=dot(p,p.yxz+33.33);return fract((p.xxy+p.yxx)*p.zyx);}
float vnoise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
  return mix(mix(h21(i),h21(i+vec2(1,0)),f.x),mix(h21(i+vec2(0,1)),h21(i+1.),f.x),f.y);}
float tnoise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return textureLod(NZ,(i+f+.5)/256.,0.).r;}
float tnoise3(vec3 p){ // cheap 3D value noise from the 2D table (two slices)
  float z=floor(p.z), f=fract(p.z); f=f*f*(3.-2.*f);
  return mix(tnoise(p.xy+z*vec2(37.,17.)), tnoise(p.xy+(z+1.)*vec2(37.,17.)), f);}
float fbm(vec2 p){float a=.5,s=0.;for(int i=0;i<5;i++){s+=a*tnoise(p);p=mat2(1.6,1.2,-1.2,1.6)*p+vec2(1.7,9.2);a*=.5;}return s;}
float fbm3(vec3 p){float a=.5,s=0.;for(int i=0;i<4;i++){s+=a*tnoise3(p);p=p*2.03+vec3(1.7,9.2,3.1);a*=.5;}return s;}
vec3 hsv(float h,float s,float v){vec3 k=clamp(abs(mod(h*6.+vec3(0,4,2),6.)-3.)-1.,0.,1.);return v*mix(vec3(1),k,s);}
mat2 rot(float a){float c=cos(a),s=sin(a);return mat2(c,-s,s,c);}
float wv(float x){float f=fract(x)*64.;int i=int(f)&63;int j=(i+1)&63;return mix(W[i],W[j],fract(f));}
float sp(float x){float f=clamp(x,0.,1.)*15.;int i=min(int(f),15);return mix(SP[i],SP[min(i+1,15)],fract(f));}
// Slow colour drift on the music clock: one eased step every DRIFT music-seconds.
#define DRIFT 120.
vec3 driftK(){ float c=MC/DRIFT, f=fract(c); f=f*f*(3.-2.*f); return vec3(floor(c),floor(c)+1.,f); }
vec3 key3(float i,vec3 a,vec3 b,vec3 c){ i=mod(i,3.); return i<.5?a:i<1.5?b:c; }
vec3 drift3(vec3 a,vec3 b,vec3 c){ vec3 k=driftK(); return mix(key3(k.x,a,b,c),key3(k.y,a,b,c),k.z); }
mat3 camMat(vec3 ro,vec3 ta,float roll){ vec3 f=normalize(ta-ro), r=normalize(cross(f,vec3(sin(roll),cos(roll),0.)));
  return mat3(r,cross(r,f),f); }
float sdCap(vec3 p,vec3 a,vec3 b,float r){vec3 pa=p-a,ba=b-a;float h=clamp(dot(pa,ba)/dot(ba,ba),0.,1.);return length(pa-ba*h)-r;}
float sdBox(vec3 p,vec3 b){vec3 q=abs(p)-b;return length(max(q,0.))+min(max(q.x,max(q.y,q.z)),0.);}
float sdEll(vec3 p,vec3 r){float k0=length(p/r),k1=length(p/(r*r));return k0*(k0-1.)/k1;}
// beats since the last kick for a given beat index (no kick in breakdown bars)
float hasKick(float bi){ float bar=floor(bi/4.); return mod(bar,16.)<12.?1.:0.; }
