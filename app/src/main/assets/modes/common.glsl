#version 300 es
precision highp float;
precision highp int;
uniform vec2 R;          // resolution
uniform float T;         // time (s)
uniform sampler2D P;     // previous feedback frame (fb pass) / current feedback (comp pass)
uniform float B,M,H,K,S,HT,BEAT; // bass, mid, high, kick, snare, hat, beat count
uniform vec4 EV;         // x: time in bar (s), y: bar index, z: phrase index, w: breakdown riser
uniform float W[64];
uniform float SP[16];
uniform vec4 AX;         // x: busy/active 0..1, y: smooth energy, z: big moment (drop), w: integrated activity (s)
uniform vec4 CA, CB;     // optional JS-driven camera (mode.cam): CA = position + roll, CB = forward + extra
uniform float FS;        // frame step dt*60 (1 at 60 fps): feedback constants are raised to / scaled by it (added for the app)
uniform float MC;        // music clock (s): real time scaled 0.6..1.4x by the music's energy
uniform vec4 AY;         // x: smoothed bass, y: smoothed highs, z: seconds into phrase, w: busy flag
uniform sampler2D E;     // Earth texture (NASA Blue Marble NG) on unit 1, if loaded
uniform float EOK;       // 1 if E holds the Earth texture
uniform float SPN;       // ps3-earth planet spin (JS-scheduled)
uniform vec4 SUNR;       // ps3-earth real-time sun direction (world, w = 1 if set)
uniform vec4 LA,LB,LC,LD,LE,LF;   // mode extras from mode.cam: ps3-earth fly-over target (dir+size, heading+archetype, params, colour, crop, extras); xbox-stars LA = (travel, swirl), LB/LC colours
uniform sampler2D NL;    // NASA Black Marble night lights (unit 5)
uniform float NLOK;
uniform sampler2D MAL, MEL, CLD, STM;   // Moon albedo / elevation (NASA SVS), Blue Marble clouds, NASA SVS star map (units 7-10)
uniform vec4 XOK;        // 1 if loaded: x moon albedo, y moon elevation, z clouds, w star map
uniform sampler2D CR;    // SRTM crop atlas (unit 6)
uniform float CROK;
uniform sampler2D EL;    // Earth elevation (NASA BMNG topography, unit 4), if loaded
uniform float ELOK;      // 1 if EL holds it
uniform sampler2D NZ;    // 256x256 random value texture (unit 2) for cheap 1-tap value noise
uniform sampler2D HM;    // optional per-mode height map (unit 3), written by hmPass() if the mode has one
#ifdef MRT
layout(location=0) out vec4 o;   // a draw with "extraTargets" adds outputs o1.. (layout(location=k), under #ifdef MRT)
#else
out vec4 o;
#endif
#define PI 3.14159265
#define TAU 6.2831853
float h11(float p){p=fract(p*.1031);p*=p+33.33;p*=p+p;return fract(p);}
float h21(vec2 p){vec3 q=fract(vec3(p.xyx)*.1031);q+=dot(q,q.yzx+33.33);return fract((q.x+q.y)*q.z);}
vec2 h22(vec2 p){vec3 q=fract(vec3(p.xyx)*vec3(.1031,.1030,.0973));q+=dot(q,q.yzx+33.33);return fract((q.xx+q.yz)*q.zy);}
float h31(vec3 p){p=fract(p*.1031);p+=dot(p,p.zyx+31.32);return fract((p.x+p.y)*p.z);}
float vnoise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
  return mix(mix(h21(i),h21(i+vec2(1,0)),f.x),mix(h21(i+vec2(0,1)),h21(i+1.),f.x),f.y);}
float vnoise3(vec3 p){vec3 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
  float a=mix(mix(h31(i),h31(i+vec3(1,0,0)),f.x),mix(h31(i+vec3(0,1,0)),h31(i+vec3(1,1,0)),f.x),f.y);
  float b=mix(mix(h31(i+vec3(0,0,1)),h31(i+vec3(1,0,1)),f.x),mix(h31(i+vec3(0,1,1)),h31(i+vec3(1,1,1)),f.x),f.y);
  return mix(a,b,f.z);}
float fbm(vec2 p){float a=.5,s=0.;for(int i=0;i<5;i++){s+=a*vnoise(p);p=mat2(1.6,1.2,-1.2,1.6)*p+vec2(1.7,9.2);a*=.5;}return s;}
float fbm3(vec3 p){float a=.5,s=0.;for(int i=0;i<6;i++){s+=a*vnoise3(p);p=p*2.02+vec3(1.7,9.2,3.1);a*=.5;}return s;}
float tnoise(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return textureLod(NZ,(i+f+.5)/256.,0.).r;}
float tnoiseP(vec2 p){ // same noise, full-precision interpolation (no hardware filter steps)
  ivec2 i=ivec2(floor(p))&255; vec2 f=fract(p); f=f*f*(3.-2.*f);
  float a=texelFetch(NZ,i,0).r, b=texelFetch(NZ,(i+ivec2(1,0))&255,0).r;
  float c=texelFetch(NZ,(i+ivec2(0,1))&255,0).r, d=texelFetch(NZ,(i+1)&255,0).r;
  return mix(mix(a,b,f.x),mix(c,d,f.x),f.y);}
vec3 hsv(float h,float s,float v){vec3 k=clamp(abs(mod(h*6.+vec3(0,4,2),6.)-3.)-1.,0.,1.);return v*mix(vec3(1),k,s);}
vec3 pal(float t,vec3 a,vec3 b,vec3 c,vec3 d){return a+b*cos(TAU*(c*t+d));}
mat2 rot(float a){float c=cos(a),s=sin(a);return mat2(c,-s,s,c);}
float wv(float x){float f=fract(x)*64.;int i=int(f)&63;int j=(i+1)&63;return mix(W[i],W[j],fract(f));}
float sp(float x){float f=clamp(x,0.,1.)*15.;int i=min(int(f),15);return mix(SP[i],SP[min(i+1,15)],fract(f));}
vec2 toUV(vec2 p){return p*vec2(R.y/R.x,1.)+.5;}
vec3 tex(vec2 p){return textureLod(P,toUV(p),0.).rgb;}
vec3 texBlur(vec2 p,float px){vec2 u=toUV(p);vec2 d=vec2(px*(R.y/1080.)*(FS==1.?1.:sqrt(FS)))/R;   // fb-only: radius in 1080p px
  return .4*textureLod(P,u,0.).rgb+.15*(textureLod(P,u+vec2(d.x,0),0.).rgb+textureLod(P,u-vec2(d.x,0),0.).rgb
        +textureLod(P,u+vec2(0,d.y),0.).rgb+textureLod(P,u-vec2(0,d.y),0.).rgb);}
float glow(float d,float w){return w*w/(d*d+w*w);}
vec3 hueShift(vec3 c,float a){ // rotate hue around the grey axis
  const vec3 k=vec3(.57735);float ca=cos(a);return c*ca+cross(k,c)*sin(a)+k*dot(k,c)*(1.-ca);}
// Slow colour drift on the music clock: one eased step every DRIFT music-seconds.
// driftK() = (current key, next key, eased 0..1); driftHue(base,step) walks the hue by
// 'step' per key; driftKey4(a,b,c,d) cycles four values.
#define DRIFT 120.
vec3 driftK(){ float c=MC/DRIFT, f=fract(c); f=f*f*(3.-2.*f); return vec3(floor(c),floor(c)+1.,f); }
float driftHue(float base,float step){ vec3 k=driftK(); return fract(base+step*(k.x+k.z)); }
float key4(float i,vec4 v){ i=mod(i,4.); return i<.5?v.x:i<1.5?v.y:i<2.5?v.z:v.w; }
float driftKey4(vec4 v){ vec3 k=driftK(); return mix(key4(k.x,v),key4(k.y,v),k.z); }
// smooth per-bar event: eased move from previous bar's random target to this bar's
float barEase(float speed){return smoothstep(0.,1.,clamp(EV.x*speed,0.,1.));}
float barRand(float salt){return h11(EV.y*1.37+salt);}
float barRandPrev(float salt){return h11((EV.y-1.)*1.37+salt);}
// Frame-rate independent feedback (added for the app; exact original values when FS==1).
float fsPow(float d){ return FS==1.?d:pow(max(d,0.),FS); }                       // per-frame decay/zoom d -> d^FS
vec2 fsPow(vec2 d){ return FS==1.?d:pow(max(d,vec2(0.)),vec2(FS)); }
float fsGain(float d){ return FS==1.?1.:(abs(1.-d)<1e-5?FS:(1.-pow(max(d,0.),FS))/(1.-d)); }   // injection gain
