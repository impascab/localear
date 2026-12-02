
// One flight over a single-tint terrain that alternates between a high cruise over the central mountain
// line and low passes weaving through the valleys (camera integrated in JS: VC above / ValleyLogic in the
// app; CA = position + roll, CB = forward + high amount, both on the flight phase). Quiet vs music is clear
// (no flashes, everything smoothed through the music presence P, CM.x): in silence the flight slows, the
// terrain settles to low rolling hills, the colours fade to a grey-blue dusk, mist rolls in and it gets
// darker; with music it speeds up, the mountains stand tall, slow bass waves roll through the ground, the
// colours are rich. The terrain reacts to the music (no light effects):
// ridges and peaks rise with the bass, and a pool of 8 "music peaks" placed beside (never on) the upcoming
// flight path rises out of the valley with the music and sinks back in quiet parts
// (VP0..VP7 = x, z, current height, radius; from VC / ValleyLogic). The light stays steady; only the tint
// drifts slowly on the music clock.
// Per-frame constants are computed once on the CPU (VC.cam / ValleyLogic) instead of per vertex:
// CX/CY = screen axes (right/up, rolled, times the focal length 1.35; CX.w = 1.35),
// CT = tint (rgb) + the music peaks' summed height (w).
// Drawn the console way:
//  * the (unchanged, hash-exact) height function is split into time-invariant parts,
//    H = H0 + B*HB + sp(|x|/14)*F3, which are cached with their analytic gradients in world-fixed,
//    wrapping clipmap layers VH0..VH2 (5 levels, .025..0.4 units per texel, finest near the camera);
//    each frame only the texels that scrolled into view are evaluated (vhLayer*);
//  * the terrain is a displaced grid mesh (terrVS/terrFS) whose vertices sit exactly on cache texels
//    (no swimming; level seams stitched); the fragment shader keeps the original shading;
//  * levels 0-2 never reach the 58-unit sky distance, so only levels 3-4 use the shader with discard
//    (early depth test / hidden surface removal stay on for the near terrain);
//  * the sky is a full-screen draw after the terrain at the far depth, so only sky pixels are shaded;
//    the composite pass draws nothing.
uniform sampler2D VH0, VH1, VH2;   // cache layers: (H0,HB,F3,-), (dH0/dx,dH0/dz,dHB/dx,dHB/dz), (dF3/dx,dF3/dz,-,-)
uniform float PT, LRESET;          // previous frame's T; 1 when the cache layers must be rebuilt
uniform vec4 PCA;                  // previous frame's CA
uniform vec4 CX, CY, CT;           // per-frame camera axes, tint (+ music peaks' summed height)
uniform vec4 CM;                   // mood: x music presence P, y terrain height scale .3+.7P, z wave phase, w wave amplitude
float moodLight(){ return .45+.55*CM.x; }   // darker in silence
uniform vec4 VP0, VP1, VP2, VP3, VP4, VP5, VP6, VP7;   // music peaks (see above)
// value noise / fbm with analytic gradients (same values as vnoise()/fbm())
vec3 vnoiseD(vec2 p){vec2 i=floor(p),f=fract(p);vec2 u=f*f*(3.-2.*f),du=6.*f*(1.-f);
  float a=h21(i),b=h21(i+vec2(1,0)),c=h21(i+vec2(0,1)),d=h21(i+1.);
  float k=a-b-c+d;
  return vec3(a+(b-a)*u.x+(c-a)*u.y+k*u.x*u.y, du.x*((b-a)+k*u.y), du.y*((c-a)+k*u.x));}
vec3 fbmD(vec2 p){float a=.5,s=0.;vec2 g=vec2(0.);mat2 J=mat2(1.);mat2 M=mat2(1.6,1.2,-1.2,1.6);
  for(int i=0;i<5;i++){vec3 n=vnoiseD(p);s+=a*n.x;g+=a*(n.yz*J);p=M*p+vec2(1.7,9.2);J=M*J;a*=.5;}
  return vec3(s,g);}
// distinct peaks scattered around the flight path (mirrored in VC.hgt / ValleyLogic.hgt for the camera)
vec3 peaksD(vec2 x){
  vec3 acc=vec3(0.); vec2 c=floor(x/7.);
  for(int j=-1;j<=1;j++) for(int i=-1;i<=1;i++){
    vec2 id=c+vec2(i,j); if(h21(id+11.)<.45) continue;
    vec2 ctr=(id+.2+.6*vec2(h21(id+13.),h21(id+17.)))*7.;
    float a=1.3+1.7*h21(id+19.), r=1.4+1.1*h21(id+23.);
    vec2 d=x-ctr; float dl=length(d)+1e-3, q=dl/r; float e=exp(-q*q*.6-q*1.1);   // sharp summit, flared base
    acc+=a*e*vec3(1.,-(1.2*q+1.1)/r*d/dl);
  }
  return acc;
}
// time-invariant parts of the height: values (H0, HB, F3)
vec3 partsH(vec2 x){
  float A=fbm(x*.18)*2.2-.6;
  float ridge=exp(-x.x*x.x*.045);
  float rf=1.-abs(fbm(x*vec2(.35,.22)+3.)*2.-1.);
  float Rg=ridge*rf*rf;
  float F3=.6*smoothstep(4.,14.,abs(x.x))*fbm(x*.5);
  float pk=peaksD(x).x;
  return vec3(A+Rg+pk,1.3*Rg+.4*pk,F3);
}
// gradients of H0 and HB
vec4 partsG(vec2 x){
  vec3 f1=fbmD(x*.18); vec2 gA=f1.yz*.18*2.2;
  float ridge=exp(-x.x*x.x*.045); vec2 dr=vec2(-.09*x.x*ridge,0.);
  vec3 f2=fbmD(x*vec2(.35,.22)+3.);
  float sgn=f2.x*2.-1.;
  float rf=1.-abs(sgn); vec2 drf=-sign(sgn)*2.*f2.yz*vec2(.35,.22);
  vec2 gR=dr*rf*rf+ridge*2.*rf*drf;
  vec2 gP=peaksD(x).yz;
  return vec4(gA+gR+gP,1.3*gR+.4*gP);
}
// gradient of F3
vec2 partsF(vec2 x){
  float ax=abs(x.x);
  float ss=smoothstep(4.,14.,ax), dss=(ax>4.&&ax<14.)?6.*((ax-4.)/10.)*(1.-(ax-4.)/10.)/10.*sign(x.x):0.;
  vec3 f3=fbmD(x*.5);
  return .6*(vec2(dss,0.)*f3.x+ss*f3.yz*.5);
}
vec2 camXZ(){ return CA.xz; }
vec2 camPrevXZ(){ return PCA.xz; }
// ---- height cache: 5 levels in one 896x648 atlas per layer; level l keeps the world texels
// k (k*s = world x/z) of a window around the camera, at texel LO + k mod LN (+1 guard row/column
// holding the window's last k + 1, for bilinear filtering across the wrap)
const float LS[5]=float[5](.025,.05,.1,.2,.4);        // texel size (world units)
const float LD0[5]=float[5](-1.5,4.,10.,22.,46.);     // band start / end (z relative to the camera)
const float LD1[5]=float[5](4.,10.,22.,46.,62.);
const float LW[5]=float[5](10.,16.,28.,52.,68.);      // half width (x)
const ivec2 LN[5]=ivec2[5](ivec2(816,236),ivec2(656,136),ivec2(576,136),ivec2(536,136),ivec2(356,56));
const ivec2 LO[5]=ivec2[5](ivec2(0,0),ivec2(0,237),ivec2(0,374),ivec2(0,511),ivec2(538,511));
const vec2 VHS=vec2(896.,648.);
int pmod(int a,int n){ int r=a-n*int(floor((float(a)+.5)/float(n))); if(r<0) r+=n; if(r>=n) r-=n; return r; }
ivec2 vhK0(int L,vec2 c){ float s=LS[L]; return ivec2(int(floor((c.x-LW[L])/s))-6,int(floor((c.y+LD0[L])/s))-6); }
int vhKof(int i,int k0,int n){ return i<n ? k0+pmod(i-k0,n) : k0+pmod(n-1-k0,n)+1; }
ivec2 vhIdx(int L,ivec2 r,vec2 c){ ivec2 k0=vhK0(L,c); return ivec2(vhKof(r.x,k0.x,LN[L].x),vhKof(r.y,k0.y,LN[L].y)); }
ivec2 vhTexel(int L,ivec2 k){ return LO[L]+ivec2(pmod(k.x,LN[L].x),pmod(k.y,LN[L].y)); }
vec2 vhUV(int L,vec2 xz){                        // bilinear (hardware) lookup, world position inside level L's window
  vec2 u=xz/LS[L], i0=floor(u);
  ivec2 c=ivec2(pmod(int(i0.x),LN[L].x),pmod(int(i0.y),LN[L].y));
  return (vec2(LO[L]+c)+.5+(u-i0))/VHS;
}
float vhSp(float x){ return sp(clamp(abs(x)/14.,0.,1.)); }
// cache update: per level up to 4 rectangles (rows / columns that scrolled into the window since the
// previous frame, each split at the wrap) are drawn into VH0..VH2 at once (one draw, multiple render targets)
#ifdef VERT
flat out int vUL;
void vhUpdVS(int vid,int iid){
  int L=iid>>2, w=iid&3, ax=w>>1;
  ivec2 N=LN[L], kc=vhK0(L,camXZ()), kp=vhK0(L,camPrevXZ());
  int c=ax==0?kc.y:kc.x, pv=ax==0?kp.y:kp.x, n=ax==0?N.y:N.x;
  bool all=LRESET>.5||abs(kc.x-kp.x)>=N.x||abs(kc.y-kp.y)>=N.y;
  int s0=1, s1=0;                                   // texel range along this axis (empty if s1<s0)
  if(all){ if(w==0){ s0=0; s1=n; } }
  else {
    int a0=1, a1=0;                                 // world indices that entered the window
    if(c>pv){ a0=max(pv+n,c); a1=c+n-1; } else if(c<pv){ a0=c; a1=min(pv-1,c+n-1); }
    int len=a1-a0+1, r0=pmod(a0,n);
    if(len>0){ if((w&1)==0){ s0=r0; s1=min(r0+len-1,n-1); } else { s0=0; s1=r0+len-1-n; } }
    if(s1==n-1) s1=n;                               // the guard row/column follows the last one
  }
  ivec2 lo=ax==0?ivec2(0,s0):ivec2(s0,0), hi=ax==0?ivec2(N.x,s1):ivec2(s1,N.y);
  if(all) { lo=ivec2(0); hi=w==0?N:ivec2(-1); }
  vUL=L;
  if(hi.x<lo.x||hi.y<lo.y){ gl_Position=vec4(2.,2.,2.,1.); return; }
  vec2 a=vec2(LO[L]+lo), b=vec2(LO[L]+hi+1), q=vec2(vid&1,vid>>1);
  gl_Position=vec4(mix(a,b,q)/R*2.-1.,0.,1.);
}
#endif
#ifdef GEOM_FS
flat in int vUL;
vec2 vhXZ(){ return vec2(vhIdx(vUL,ivec2(gl_FragCoord.xy)-LO[vUL],camXZ()))*LS[vUL]; }
#ifdef MRT
layout(location=1) out vec4 o1;
layout(location=2) out vec4 o2;
// all three cache layers in one pass (o = VH0, o1 = VH1, o2 = VH2): each noise is evaluated once
// (value and gradient from fbmD), the same values as partsH/partsG/partsF
vec4 vhUpdAll(){
  vec2 x=vhXZ();
  vec3 f1=fbmD(x*.18);
  float A=f1.x*2.2-.6; vec2 gA=f1.yz*.18*2.2;
  float ax=abs(x.x);
  float Rg=0.; vec2 gR=vec2(0.);
  if(ax<16.){                                   // (the ridge weight is < 1e-5 beyond 16)
    float ridge=exp(-x.x*x.x*.045); vec2 dr=vec2(-.09*x.x*ridge,0.);
    vec3 f2=fbmD(x*vec2(.35,.22)+3.);
    float sgn=f2.x*2.-1., rf=1.-abs(sgn); vec2 drf=-sign(sgn)*2.*f2.yz*vec2(.35,.22);
    Rg=ridge*rf*rf; gR=dr*rf*rf+ridge*2.*rf*drf;
  }
  vec3 pk=peaksD(x);
  float ss=smoothstep(4.,14.,ax), dss=(ax>4.&&ax<14.)?6.*((ax-4.)/10.)*(1.-(ax-4.)/10.)/10.*sign(x.x):0.;
  vec3 f3=ax>4.?fbmD(x*.5):vec3(0.);            // (side mountains: weight exactly 0 within 4 of the centre line)
  o1=vec4(gA+gR+pk.yz,1.3*gR+.4*pk.yz);
  o2=vec4(.6*(vec2(dss,0.)*f3.x+ss*f3.yz*.5),0.,0.);
  return vec4(A+Rg+pk.x,1.3*Rg+.4*pk.x,.6*ss*f3.x,0.);
}
#endif
#endif
// camera: CA = position, CB = forward (unit), CX/CY = rolled screen axes times the focal length
// (focal 1.35)
vec2 camProj(vec3 d){ return vec2(dot(d,CX.xyz),dot(d,CY.xyz)); }
// music peaks: (height, gradient); same profile as peaksD, zero beyond 2.8 radii (< .2 % of the height).
// Straight-line code on the uniforms (no local array / dynamic index: that spills on some GPUs).
void riseP(inout vec3 acc,vec2 x,vec4 s){
  float r=s.w;
  vec2 d=x-s.xy; float d2=dot(d,d);
  if(s.z<.005||d2>7.84*r*r) return;            // cheap reject before any sqrt/exp
  float dl=sqrt(d2)+1e-3, q=dl/r;
  float e=exp(-q*q*.6-q*1.1);
  acc+=s.z*e*vec3(1.,-(1.2*q+1.1)/r*d/dl);
}
vec3 riseD(vec2 x){
  vec3 acc=vec3(0.);
  if(CT.w<.005) return acc;                    // (uniform) every peak is down: nothing to do
  riseP(acc,x,VP0); riseP(acc,x,VP1); riseP(acc,x,VP2); riseP(acc,x,VP3);
  riseP(acc,x,VP4); riseP(acc,x,VP5); riseP(acc,x,VP6); riseP(acc,x,VP7);
  return acc;
}
vec3 fbPass(vec2 p){return vec3(0.);}
// fbm() with the shared noise texture (one fetch per octave instead of four hashes)
float tfbm(vec2 p){float a=.5,s=0.;for(int i=0;i<5;i++){s+=a*tnoise(p);p=mat2(1.6,1.2,-1.2,1.6)*p+vec2(1.7,9.2);a*=.5;}return s;}
// the terrain streaks: octave 5 (sub-pixel at every distance, amplitude 1/32) replaced by its mean
float tfbm4(vec2 p){float a=.5,s=0.;for(int i=0;i<4;i++){s+=a*tnoise(p);p=mat2(1.6,1.2,-1.2,1.6)*p+vec2(1.7,9.2);a*=.5;}return s+.015625;}
// Slow colour drift: orange-red -> green -> blue -> (via purple) orange-red, 120 s per change, eased.
// (CT.rgb = this, computed once per frame on the CPU: VC.cam / ValleyLogic.frame)
//   cyc=MC/DRIFT, seg=mod(floor(cyc),3.), f=smoothstep(0.,1.,fract(cyc));   // music clock
//   a=seg<.5?.04:(seg<1.5?.31:.56), b=seg<.5?.31:(seg<1.5?.56:1.04);
//   tint=hsv(fract(mix(a,b,f)),.75,1.);
vec3 tintC(){ return CT.rgb; }   // (already faded toward a grey-blue dusk by 1-P on the CPU)
// slow bass-driven waves rolling through the ground (height, gradient); still in silence
vec3 waveD(vec2 x){
  if(CM.w<.001) return vec3(0.);
  vec2 d1=vec2(.6,.8), d2=vec2(-.8,.6);
  float a1=dot(x,d1)*.9-CM.z, a2=dot(x,d2)*.55-.7*CM.z;
  return CM.w*vec3(sin(a1)+.6*sin(a2), .9*cos(a1)*d1+.33*cos(a2)*d2);
}
vec3 skyCol(vec2 p){                    // sky and cloud ceiling (drawn after the terrain, see skyFS)
  vec3 tn=tintC();
  vec3 rd=normalize(p.x*CX.xyz+p.y*CY.xyz+CX.w*CX.w*CB.xyz);   // = the rolled ray of focal length CX.w
  vec3 sky=mix(tn*.55,tn*.04,smoothstep(-.02,.35,rd.y));
  sky+=mix(tn,vec3(1.),.35)*.55*exp(-abs(rd.y-.01)*18.)*.9;   // steady horizon glow
  if(rd.y>0.){   // cloud ceiling (only visible above the horizon)
    float cl=tfbm4(rd.xz/max(rd.y,.04)*.7+vec2(0,T*.08));   // (octave 5 -> its mean, as for the streaks)
    sky=mix(sky,tn*.02,smoothstep(.45,.75,cl)*smoothstep(.0,.15,rd.y)*.9);
  }
  float mist=1.-CM.x;                                         // silence: mist hides the horizon
  sky=mix(sky,tn*(.5+.15*mist),mist*exp(-max(rd.y,0.)*6.)*.6);
  return sky*moodLight();
}
vec3 compPass(vec2 p){ return vec3(0.); }   // everything is drawn by the terrain and sky draws
#ifdef VERT
out vec3 vW; out vec2 vRz; flat out int vL;
// one draw per level, one instance = one row strip of quads; vertices every 2 cache texels
// (strip rows / vertices per level: 89/606, 62/646, 62/566, 62/526, 22/346)
float vhHk(int L,ivec2 k){ vec4 h=texelFetch(VH0,vhTexel(L,k),0); return h.x+B*h.y+vhSp(float(k.x)*LS[L])*h.z; }
void terrVSL(int L,int vid,int r){
  float s=LS[L], v=2.*s;
  vec2 c=camXZ();
  // band start, snapped to this level's grid; level 0's mesh starts .3 behind the camera instead of 1.5 (the rows
  // further back are always more than 60 degrees off the view axis, the cache keeps the full window)
  int bn=int(floor((c.y+(L==0?-.3:LD0[L]))/v));
  int nRows=2*int(floor((c.y+LD1[L])/(2.*v)))-bn;            // band end, snapped to the next level's grid
  int rr=min(r+(vid&1),nRows);
  // mesh half width: the cache's, except level 0 (7.5 instead of 10: over the whole flight no visible point
  // of the level-0 band is more than 6.74 sideways from the camera; computed with the widest FOV + 3 %)
  float mw=L==0?7.5:LW[L];
  int cx0=int(floor((c.x-mw)/v));
  int cc=min(vid>>1,int(2.*mw/v)+2);
  ivec2 kv=ivec2(cx0+cc,bn+rr), k=kv*2;
  float h=vhHk(L,k);
  if(rr==nRows && L<4 && (kv.x&1)==1) h=.5*(vhHk(L,k-ivec2(2,0))+vhHk(L,k+ivec2(2,0)));   // stitch to the coarser level
  vec3 P=vec3(float(k.x)*s,h*CM.y,float(k.y)*s);              // flattened to low rolling hills in silence
  vec3 rz=riseD(P.xz)+waveD(P.xz); P.y+=rz.x;                 // music peaks + waves (gradient to the fragment shader)
  vRz=rz.yz;
  vec3 d=P-CA.xyz; float zs=dot(d,CB.xyz);
  vec2 pr=camProj(d);                                         // inverse of the original ray setup
  const float zn=.02, zf=200.;
  gl_Position=vec4(pr.x*2.*R.y/R.x,pr.y*2.,(zs*(zf+zn)-2.*zf*zn)/(zf-zn),zs);
  vW=P; vL=L;
}
void terrVS0(int v,int i){ terrVSL(0,v,i); }
void terrVS1(int v,int i){ terrVSL(1,v,i); }
void terrVS2(int v,int i){ terrVSL(2,v,i); }
void terrVS3(int v,int i){ terrVSL(3,v,i); }
void terrVS4(int v,int i){ terrVSL(4,v,i); }
#endif
#ifdef GEOM_FS
in vec3 vW; in vec2 vRz; flat in int vL;
vec4 terrShade(float t){
  vec3 tn=CT.rgb, ro=CA.xyz;
  vec3 q=vW, rd=(q-ro)/t;
  vec2 uv=vhUV(vL,q.xz);
  vec4 g1=textureLod(VH1,uv,0.), g2=textureLod(VH2,uv,0.);
  vec2 gr=(g1.xy+B*g1.zw+vhSp(q.x)*g2.xy)*CM.y+vRz.xy;          // analytic gradient from the cache + peaks + waves
  vec3 n=normalize(vec3(-gr.x,1.,-gr.y));
  vec3 L=normalize(vec3(.3,.55,1.));
  float dif=max(dot(n,L),0.);
  float rm=1.-max(dot(n,-rd),0.), rim=rm*rm*rm;
  float streak=tfbm4(vec2(q.x*6.,q.z*.15));
  float d2=dif*dif, d4=d2*d2, d8=d4*d4;
  vec3 base=tn*(.04+.35*d2)+mix(tn,vec3(1.),.12)*rim*.4+vec3(1.)*(d8*d8)*.12;
  base*=.6+.6*streak;
  base+=mix(tn,vec3(1.),.08)*.18*smoothstep(.8,1.8,q.y-1.)*.25;   // high ground slightly lighter (steady)
  float mist=1.-CM.x;                                             // silence: valley mist rolls in (thickest low down)
  float dens=.03+mist*(.025+.06*exp(-max(q.y+.2,0.)*1.3));
  vec3 fogc=tn*(.5+.15*mist);
  return vec4(max(mix(base,fogc,1.-exp(-t*dens)),0.)*moodLight(),1.);
}
vec4 terrFS(){ return terrShade(length(vW-CA.xyz)); }   // levels 0-2: always nearer than 58
vec4 terrFSd(){                                       // levels 3-4
  float t=length(vW-CA.xyz);
  if(t>58.) discard;                    // the ray march gave up at 58 (sky beyond)
  return terrShade(t);
}
#endif
// sky: full-screen quad at the far depth, drawn after the terrain (depth less): only sky pixels are shaded
#ifdef VERT
void skyVS(int vid,int iid){ gl_Position=vec4(float(vid&1)*2.-1.,float(vid>>1)*2.-1.,.99999,1.); }
#endif
#ifdef GEOM_FS
vec4 skyFS(){ return vec4(skyCol((gl_FragCoord.xy-.5*R)/R.y),1.); }
#endif
