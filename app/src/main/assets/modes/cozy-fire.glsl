// ---------------- Cozy Fire (indoor fireplace at Christmas) ----------------
// A stone fireplace seen from the room: an arched opening in a stone chimney breast (CC0 ledgestone
// with hand-built dressed voussoirs and quoins), a sooty brick firebox, a slate hearth, a cherry mantel
// with a pine garland of lights, pillar candles, knit stockings and a wreath. Walls/floors are analytic
// planes; mantel, garland, candles, stockings and wreath are a small SDF; the logs are split firewood
// (capsule SDF, bark texture, cracked glowing char); flames are layered noise tongues on two planes
// through the log stack; smoke, sparks and candle flames are analytic.
// Console-style split (same look): the static scene (geometry, textures, normals, char, and the baked
// light of the room: fire light through the opening, hearth bounce, bulb and candle light, AO) is baked
// into a fixed-size G-buffer (layers FG0..FG2) by ONE multiple-render-target draw (fireBake) that renders
// one horizontal band per frame (BAKE_N bands, counted in the 1x1 layer FP, which restarts on LRESET), so
// there is never a long frame; a re-bake (time jump) rewrites the same content. Each frame the composite
// lights it (moving fire lights in the firebox, one scalar per baked term outside, glowing cracks, hearth
// embers, live candle flames) and adds the flames, whose temperature field (smooth noise, plus the smoke
// density) is evaluated at half resolution into layer FL (fireFlameVS/FS). Kick embers are sprites.
// Music only accentuates; uniforms from ChristmasLogic: XM.x = music presence (0 in silence, rises ~1.5 s,
// falls ~3 s), GZ.w = slow light energy. The flames advect at a constant speed (noise phase T*const: they
// never pause or run backwards). Silence: low flames over glowing coals, candles nearly out, lights off,
// no sparks, a darker room. Music: full fire, the room glow swells softly (GZ.w), bulbs switch on one by one
// and turn red/green/gold/blue with energy, candles flicker and stretch with the highs.
uniform sampler2D FG0, FG1, FG2;   // G-buffer (960x540): (albedo, surface id), (normal, ray distance), (see sceneG)
uniform sampler2D FL;              // half resolution: flame "temperature" of the two flame planes, smoke density
uniform sampler2D FP;              // 1x1 bake counter (frames since the last LRESET, /255)
uniform float LRESET;
float FI;      // fire intensity (bass, busy, quiet)
vec3 LP;       // main fire light
#define BAKE_N 16.
#define BX 1.6     // half width of the opening (z=0)
#define BB 1.15    // half width at the back (z=ZB)
#define ZB 1.25    // back wall depth
#define YS 1.42    // arch springing line
#define AR .72     // arch rise (elliptical arch, crown at YS+AR)
#define ZS .28     // wall thickness at the arch (soffit depth)
#define CW 3.4     // chimney breast half width (fills the frame)
#define YF -.16    // room floor (the hearth slab is YF..0)
#define MT 2.64    // mantel shelf top
#define GAY 2.56   // garland anchors (on the mantel front)
#define GAZ -.5
#define FSPD 1.    // flame advection speed: constant (never scaled by the music)
const vec3 RO0=vec3(0.,1.42,-4.), TA0=vec3(0.,1.27,0.);   // camera close to the fire (static: the G-buffer and the live parts match)
const mat3 CAM=mat3(-1.00000000,0.00000000,0.00000000, 0.00000000,0.99929762,0.03747366, 0.00000000,-0.03747366,0.99929762);   // = camMat(RO0,TA0,0.) (precomputed: update with the camera)

// ---- logs: split firewood
float sdLog(vec3 p,vec3 a,vec3 b,float r,vec3 sd){ // capped cylinder, bumpy; sd != 0: split (keeps dot(p-a,sd) < r*.2)
  vec3 ba=b-a, pa=p-a; float baba=dot(ba,ba), paba=dot(pa,ba);
  float x=length(pa*baba-ba*paba)-r*baba, y=abs(paba-baba*.5)-baba*.5;
  float x2=x*x, y2=y*y*baba;
  float d=(max(x,y)<0.)?-min(x2,y2):(((x>0.)?x2:0.)+((y>0.)?y2:0.));
  float e=sign(d)*sqrt(abs(d))/baba;
  if(dot(sd,sd)>0.){ float pl=dot(pa,sd)-r*.1, h=clamp(.5+.5*(pl-e)/.05,0.,1.); e=mix(e,pl,h)+.05*h*(1.-h); }   // split face, rounded edges
  return e>.06?e-.012:e-.012*tnoise3(p*9.)-.018*tnoise3(p*2.7)+.003;
}
const vec3 LA0=vec3(-1.05,.13,.32), LB0=vec3(.2,.15,.28);
const vec3 LA1=vec3(-.65,.14,.86),  LB1=vec3(.95,.14,.8);
const vec3 LA2=vec3(.02,.1,.22),    LB2=vec3(.5,.66,.72);
const vec3 LA3=vec3(.3,.12,.38),    LB3=vec3(1.08,.13,.56);
const vec3 LA4=vec3(-.95,.1,.6),    LB4=vec3(-.25,.48,.74);
vec3 splitN(vec3 a,vec3 b,vec3 s){ vec3 ax=normalize(b-a); return normalize(s-ax*dot(s,ax)); }
vec3 logSplit(int id){   // split face normals (toward the camera and up); logs 0, 1 and 4 are round
  if(id==2) return splitN(LA2,LB2,vec3(.6,.2,-1.));
  if(id==3) return splitN(LA3,LB3,vec3(-.2,.8,-1.));
  return vec3(0.);
}
float mapL(vec3 p,out int id){
  float d=sdLog(p,LA0,LB0,.15,logSplit(0)); id=0; float e;
  e=sdLog(p,LA1,LB1,.14,vec3(0.)); if(e<d){d=e;id=1;}
  e=sdLog(p,LA2,LB2,.14,logSplit(2)); if(e<d){d=e;id=2;}
  e=sdLog(p,LA3,LB3,.13,logSplit(3)); if(e<d){d=e;id=3;}
  e=sdLog(p,LA4,LB4,.10,vec3(0.)); if(e<d){d=e;id=4;}
  return d;
}
float mapL(vec3 p){ int i; return mapL(p,i); }
vec3 nrmL(vec3 p){ vec2 k=vec2(1,-1)*.003;
  return normalize(k.xyy*mapL(p+k.xyy)+k.yyx*mapL(p+k.yyx)+k.yxy*mapL(p+k.yxy)+k.xxx*mapL(p+k.xxx)); }
vec3 fireLight(vec3 p,vec3 n){
  vec3 acc=vec3(0.);
  for(int i=0;i<3;i++){
    float fi=float(i)-1.;
    vec3 lp=LP+vec3(fi*.45+.08*sin(T*(3.+fi)+fi),(.1-abs(fi)*.15)+.1*sin(T*5.3+fi*2.),0.);
    vec3 l=lp-p; float d2=dot(l,l); l*=inversesqrt(d2);
    acc+=vec3(1.,.5,.2)*max(dot(n,l),0.)/(.25+d2*2.2)*(i==1?1.1:.6);
  }
  return acc*FI;
}

// ---- fireplace geometry
float openD(vec2 h){   // signed distance to the arched opening in the plane z=0 (< 0 inside)
  if(h.y<YS) return max(abs(h.x)-BX,-h.y);
  vec2 e=vec2(h.x/BX,(h.y-YS)/AR); float l=length(e);
  vec2 g=vec2(e.x/BX,e.y/AR)/max(l,1e-4);
  return (l-1.)/max(length(g),1e-4);
}
// dressed stones around the opening (hand-built): 15 voussoirs with a keystone on the arch, long/short
// quoins on the jambs. x: relief height (toward the room), y: stone hash, z: 1 on a dressed stone
vec3 dressed(vec2 h){
  float d=openD(h);
  if(d<0.) return vec3(0.);
  if(h.y>=YS){
    vec2 e=vec2(h.x/BX,(h.y-YS)/AR);
    float f=atan(e.y,e.x)/PI*15., id=floor(f);
    float key=1.-step(.5,abs(id-7.));
    float rw=.31+.09*key+.04*(h11(id*3.7)-.5);
    if(d>rw) return vec3(0.);
    float rad=length(vec2(h.x,h.y-YS))+d;
    float ed=min(min(f-id,1.-f+id)*PI/15.*rad,min(d,rw-d));
    return vec3(smoothstep(0.,.03,ed)*(.035+.02*key),h11(id*7.1+1.),1.);
  }
  float c=floor(h.y/.284), w=mod(c,2.)<.5?.44:.29;
  if(d>w) return vec3(0.);
  float fy=fract(h.y/.284)*.284;
  float ed=min(min(fy,.284-fy),min(d,w-d));
  return vec3(smoothstep(0.,.025,ed)*.035,h11(c*5.3+step(0.,h.x)*11.),1.);
}
// garland: parabolic swags between anchors on the mantel front; stockings hang at x=+-2, +-2.6
const float GA[9]=float[9](-2.95,-2.6,-2.,-1.,0.,1.,2.,2.6,2.95);
const float GS[8]=float[8](.06,.1,.2,.2,.2,.2,.1,.06);
int garSeg(float x){ int k=0; for(int i=1;i<8;i++) if(x>GA[i]) k=i; return k; }
vec2 garY(float x){   // centre-line height and slope
  int k=garSeg(x); float x0=GA[k],x1=GA[k+1],u=(x-x0)/(x1-x0),s=GS[k];
  return vec2(GAY-s*4.*u*(1.-u),-s*4.*(1.-2.*u)/(x1-x0));
}
float bulbN(int k){ return max(1.,floor((GA[k+1]-GA[k])/.19+.5)); }
vec3 bulbPos(int k,float j){
  float nb=bulbN(k), u=(j+.5)/nb;
  return vec3(mix(GA[k],GA[k+1],u),GAY-GS[k]*4.*u*(1.-u)-.05+.02*sin(j*2.1+float(k)),GAZ-.05);
}
// pillar candles on the shelf: x, z, height, radius
const vec4 CND[5]=vec4[5](vec4(2.26,-.2,.34,.075),vec4(2.48,-.15,.24,.068),vec4(2.68,-.23,.2,.062),
                          vec4(-2.3,-.18,.27,.072),vec4(-2.53,-.22,.38,.076));
// stockings: x, toe direction, colour (0 red, 1 green), tilt
const vec4 STK[4]=vec4[4](vec4(-2.6,-1.,1.,.04),vec4(-2.,-1.,0.,-.03),vec4(2.,-1.,0.,.03),vec4(2.6,-1.,1.,-.04));
const vec3 WRC=vec3(0.,2.95,-.08);   // wreath centre
float fluff(vec3 p,float s){ return .012-.04*tnoise3(p*26.+s); }
// mantel, garland + bulbs, shelf bough, stockings, candles, wreath (ids: 20 mantel, 32 pine, 33 bulb,
// 36 wreath, 37 bow, 40+i stocking, 44+i cuff, 50+i candle, 55+i wick)
float mapX(vec3 p,out int id){
  float d=sdBox(p-vec3(0.,2.52,-.21),vec3(2.93,.10,.21))-.02; id=20;
  float e;
  float db=sdBox(p-vec3(0.,2.45,-.5),vec3(3.05,.24,.12));
  if(db<.04){
    float px=clamp(p.x,-2.95,2.95); vec2 g=garY(px);
    e=(length(vec3(p.x-px,(p.y-g.x)*inversesqrt(1.+g.y*g.y),p.z-GAZ))-.07+fluff(p,0.))*.8;
    if(e<d){d=e;id=32;}
    int k=garSeg(p.x); float nb=bulbN(k);
    float j=clamp(floor((p.x-GA[k])/(GA[k+1]-GA[k])*nb),0.,nb-1.);
    for(int o=-1;o<=1;o++){ float jj=j+float(o); if(jj<0.||jj>nb-1.) continue;
      e=length((p-bulbPos(k,jj))*vec3(1.,.8,1.))-.022; if(e<d){d=e;id=33;} }
  } else d=min(d,db);
  db=sdBox(p-vec3(0.,2.71,-.27),vec3(3.,.12,.15));
  if(db<.04){
    float px=clamp(p.x,-2.9,2.9);
    e=(length(vec3(p.x-px,p.y-2.7-.02*sin(px*3.1),p.z+.27-.05*sin(px*2.3+1.)))-.07+fluff(p,7.))*.8;
    if(e<d){d=e;id=32;}
  } else d=min(d,db);
  db=sdBox(p-vec3(0.,2.02,-.53),vec3(2.95,.45,.16));
  if(db<.04&&abs(p.x)>1.65){
    for(int i=0;i<4;i++){
      vec4 s=STK[i]; vec3 q=p-vec3(s.x,0.,-.53);
      q.xy=rot(s.w)*(q.xy-vec2(0.,2.4))+vec2(0.,2.4); q.z*=1.6;
      float leg=sdCap(q,vec3(0.,2.34,0.),vec3(0.,1.98,0.),.105);
      float foot=sdCap(q,vec3(0.,1.95,0.),vec3(s.y*.17,1.89,0.),.095);
      float hh=clamp(.5+.5*(foot-leg)/.07,0.,1.);
      float b=(mix(foot,leg,hh)-.07*hh*(1.-hh))*.6;
      float cf=(sdCap(q,vec3(0.,2.29,0.),vec3(0.,2.39,0.),.126)+.006*tnoise3(p*60.))*.6;
      if(b<d){d=b;id=40+i;}
      if(cf<d){d=cf;id=44+i;}
    }
  } else d=min(d,max(db,.02));
  if(abs(p.x)>2.1&&p.y>MT-.03){
    for(int i=0;i<5;i++){
      vec4 c=CND[i]; vec3 q=p-vec3(c.x,MT,c.y);
      vec2 w=vec2(length(q.xz)-c.w+.015,abs(q.y-c.z*.5)-c.z*.5+.015);
      e=min(max(w.x,w.y),0.)+length(max(w,0.))-.015; if(e<d){d=e;id=50+i;}
      e=sdCap(q,vec3(0.,c.z-.01,0.),vec3(.002,c.z+.018,0.),.0035); if(e<d){d=e;id=55+i;}
    }
  }
  if(abs(p.x)<.45&&p.y>2.6){
    vec3 q=p-WRC;
    e=(length(vec2(length(q.xy)-.25,q.z))-.07+fluff(p,3.))*.8; if(e<d){d=e;id=36;}
    vec3 b=p-vec3(0.,2.72,-.33); b.x=abs(b.x);
    e=sdEll(b-vec3(.07,.02,0.),vec3(.07,.042,.028));
    e=min(e,length(b)-.028);
    e=min(e,sdCap(b,vec3(.01,-.01,0.),vec3(.065,-.14,-.01),.015));
    if(e<d){d=e;id=37;}
  }
  return d;
}
float mapX(vec3 p){ int i; return mapX(p,i); }
vec3 nrmX(vec3 p){ vec2 k=vec2(1,-1)*.002;
  return normalize(k.xyy*mapX(p+k.xyy)+k.yyx*mapX(p+k.yyx)+k.yxy*mapX(p+k.yxy)+k.xxx*mapX(p+k.xxx)); }
vec3 wreathBulb(float i){ float a=(i+.5)/14.*TAU; return WRC+vec3(cos(a)*.26,sin(a)*.26,-.1); }
// baked light outside the firebox: x = fire light through the opening + hearth bounce (scaled live by
// the fire), y = garland/wreath bulbs, z = candles, w = ambient occlusion
vec4 roomLight(vec3 p,vec3 n,int cand){
  float s=0.;
  if(p.z<-.001){
    for(int i=0;i<6;i++){
      vec3 f=vec3(float(i-i/3*3-1)*.8,i<3?.35:.95,.35);
      vec3 l=f-p; float d2=dot(l,l); vec3 ld=l*inversesqrt(d2);
      vec3 x0=p+l*(-p.z/l.z);
      s+=max(dot(n,ld),0.)*smoothstep(.06,-.12,openD(x0.xy))/(.3+d2*.5);
    }
    s*=.6;
  }
  float ao=clamp(.35+.65*mapX(p+n*.1)/.1,0.,1.);
  vec3 bl=vec3(0.,.05,-.7)-p; float bd=dot(bl,bl);
  float bounce=(dot(n,bl*inversesqrt(bd))*.6+.4)*1.1/(1.+bd*.16);
  float bul=0., can=0.;
  for(int k=0;k<8;k++){ float nb=bulbN(k);
    for(int j=0;j<5;j++){ if(float(j)>=nb) break; vec3 l=bulbPos(k,float(j))-p; float d2=dot(l,l);
      bul+=(max(dot(n,l)*inversesqrt(d2),0.)*.8+.2)*.0018/(d2+.0025); } }
  for(int j=0;j<14;j++){ vec3 l=wreathBulb(float(j))-p; float d2=dot(l,l);
    bul+=(max(dot(n,l)*inversesqrt(d2),0.)*.8+.2)*.0005/(d2+.002); }
  for(int i=0;i<5;i++){ vec4 c=CND[i]; vec3 l=vec3(c.x,MT+c.z+.05,c.y)-p; float d2=dot(l,l);
    float vis=(p.y>MT-.01||p.z<-.45)?1.:0.;
    if(i==cand) vis=0.;
    can+=vis*(max(dot(n,l)*inversesqrt(d2),0.)*.8+.2)*.01/(d2+.004); }
  return vec4(s+bounce*ao,bul,can,ao);
}
// ---- static scene -> G-buffer (baked by fireBake, one band per frame)
void sceneG(vec2 p,out vec4 g0,out vec4 g1,out vec4 g2){
  vec3 ro=RO0;
  vec3 rd=camMat(ro,TA0,0.)*normalize(vec3(p,1.5));
  float tw=1e9; vec3 n=vec3(0.); vec2 uv=vec2(0.); int wid=-1, mat=0;
  // chimney breast face (around the arched opening), room wall beside it, hearth slab, floors
  { float t=-ro.z/rd.z; vec3 h=ro+rd*t; if(t>0.&&abs(h.x)<CW&&h.y>YF&&openD(h.xy)>0.){ tw=t; n=vec3(0,0,-1); wid=6; mat=10; } }
  { float t=(.5-ro.z)/rd.z; vec3 h=ro+rd*t; if(t>0.&&t<tw&&abs(h.x)>=CW&&h.y>YF){ tw=t; n=vec3(0,0,-1); wid=6; mat=14; } }
  { float t=-ro.y/rd.y; vec3 h=ro+rd*t;
    if(t>0.&&t<tw){ if(h.z>0.&&h.z<ZB){ tw=t; n=vec3(0,1,0); uv=h.xz; wid=3; }
                    else if(h.z<=0.&&h.z>-.85&&abs(h.x)<2.45){ tw=t; n=vec3(0,1,0); wid=6; mat=11; } } }
  { float t=(-.85-ro.z)/rd.z; vec3 h=ro+rd*t; if(t>0.&&t<tw&&abs(h.x)<2.45&&h.y<0.&&h.y>YF){ tw=t; n=vec3(0,0,-1); wid=6; mat=12; } }
  { float t=(YF-ro.y)/rd.y; vec3 h=ro+rd*t; if(t>0.&&t<tw){ tw=t; n=vec3(0,1,0); wid=6; mat=13; } }
  // firebox: back wall, two splayed side walls, arch soffit
  { float t=(ZB-ro.z)/rd.z; vec3 h=ro+rd*t; if(t>0.&&t<tw&&abs(h.x)<BB&&h.y>0.){ tw=t; n=vec3(0,0,-1); uv=h.xy; wid=0; } }
  for(int s=0;s<2;s++){
    float sg=s==0?1.:-1.;
    vec2 d=normalize(vec2(sg*(BB-BX),ZB)); vec2 nn=vec2(-d.y,d.x)*sg;
    if(nn.x*sg>0.) nn=-nn;
    vec3 N=vec3(nn.x,0.,nn.y); float t=-dot(ro-vec3(sg*BX,0.,0.),N)/dot(rd,N);
    vec3 h=ro+rd*t;
    if(t>0.&&t<tw&&h.z>0.&&h.z<ZB&&h.y>0.){ tw=t; n=N; uv=vec2(length(h.xz-vec2(sg*BX,0.))*sg,h.y); wid=1+s; }
  }
  { vec2 o2=vec2(ro.x/BX,(ro.y-YS)/AR), d2=vec2(rd.x/BX,rd.y/AR);
    float a=dot(d2,d2), b=dot(o2,d2), c=dot(o2,o2)-1., D=b*b-a*c;
    if(D>0.){ float t=(-b+sqrt(D))/a; vec3 h=ro+rd*t;
      if(t>0.&&t<tw&&h.y>YS&&h.z>0.&&h.z<ZS){ tw=t; n=normalize(vec3(-h.x/(BX*BX),-(h.y-YS)/(AR*AR),0.)); uv=vec2(atan(h.y-YS,h.x)*1.2,h.z); wid=4; } } }
  // mantel and decorations (SDF)
  float te=1e9; int eid=0;
  {
    vec3 bmin=vec3(-3.1,1.65,-.72), bmax=vec3(3.1,3.4,.02);
    vec3 i0=(bmin-ro)/rd, i1=(bmax-ro)/rd; vec3 mn=min(i0,i1), mx=max(i0,i1);
    float ta0=max(max(mn.x,mn.y),mn.z), tb0=min(min(mx.x,mx.y),mx.z);
    if(tb0>max(ta0,0.)&&ta0<tw){ float t=max(ta0,0.), tend=min(tb0,tw);
      for(int i=0;i<80;i++){ vec3 pp=ro+rd*t; float d=mapX(pp,eid); if(d<.001*t){te=t;break;} t+=d; if(t>tend) break; } }
  }
  // logs
  float tl=1e9; int lid=0;
  if(wid>=0&&wid<5){
    float t=0.;
    vec3 bmin=vec3(-1.25,0.,0.05), bmax=vec3(1.25,.85,1.);
    vec3 i0=(bmin-ro)/rd, i1=(bmax-ro)/rd; vec3 mn=min(i0,i1), mx=max(i0,i1);
    float ta0=max(max(mn.x,mn.y),mn.z), tb0=min(min(mx.x,mx.y),mx.z);
    if(tb0>max(ta0,0.)){ t=max(ta0,0.);
      for(int i=0;i<48;i++){ vec3 pp=ro+rd*t; float d=mapL(pp,lid); if(d<.003){tl=t;break;} t+=d*.9; if(t>tb0) break; } }
  }
  if(tl<tw&&tl<te){
    vec3 pp=ro+rd*tl, nl=nrmL(pp);
    vec3 a=LA0,b=LB0; float rr=.15;
    if(lid==1){a=LA1;b=LB1;rr=.14;} else if(lid==2){a=LA2;b=LB2;rr=.14;} else if(lid==3){a=LA3;b=LB3;rr=.13;} else if(lid==4){a=LA4;b=LB4;rr=.1;}
    vec3 sd=logSplit(lid);
    vec3 ax=normalize(b-a); float al=dot(pp-a,ax);
    vec3 rad=pp-a-ax*al; vec3 u1=normalize(cross(ax,vec3(0,1,0)+vec3(.01))), u2=cross(ax,u1);
    float ang=atan(dot(rad,u2),dot(rad,u1));
    float split=dot(sd,sd)>0.?1.-smoothstep(.004,.012,abs(dot(pp-a,sd)-rr*.1)):0.;   // on the split face
    // alligator char: voronoi cells (stretched along the grain), cracks = cell borders
    vec2 cg=vec2(al/.085,ang*rr/.05)+float(lid)*7.3;
    if(split>.5) cg=vec2(al/.07,dot(rad,cross(ax,sd))/.035)+float(lid)*3.1;
    cg+=vec2(tnoise(cg*.6+3.),tnoise(cg*.6))*.85;
    vec2 ci0=floor(cg); float f1=9., f2=9.; vec2 ci=ci0;
    for(int yy=-1;yy<=1;yy++) for(int xx=-1;xx<=1;xx++){
      vec2 c=ci0+vec2(xx,yy); vec2 o=c+.05+.9*h22(c)-cg; float dd=dot(o,o);
      if(dd<f1){ f2=f1; f1=dd; ci=c; } else if(dd<f2) f2=dd; }
    float edge=sqrt(f2)-sqrt(f1);
    float crack=(1.-smoothstep(.025,.085,edge))*smoothstep(.25,.55,tnoise(cg*.5+float(lid)*5.));
    float hb=h21(ci+float(lid)*17.);
    float cap=smoothstep(.6,.8,abs(dot(nl,ax)))*(1.-step(.04,al)*step(al,length(b-a)-.04));   // cut end: growth rings
    float ringc=1.-smoothstep(.0,.25,abs(fract(length(rad)/rr*5.+.3*tnoise(rad.xy*40.))-.5)*2.-.6);
    crack=mix(crack,ringc*.5,cap);
    vec3 charc=vec3(.06,.045,.035)*(.6+.8*hb)+vec3(.12,.1,.09)*smoothstep(.7,1.,hb)*.6;
    // CC0 bark_brown_02 on the cooler outer parts; pale split wood with grain on the split faces
    vec2 buv=vec2(al*1.4,ang*rr*1.4+float(lid)*.37);
    vec3 bark=pow(texture(T2,buv).rgb,vec3(2.2))*1.1;
    vec3 bn=texture(T3,buv).rgb*2.-1.;
    vec3 tA=normalize(cross(ax,nl));
    vec3 wood=vec3(.42,.26,.13)*(.8+.25*sin(dot(rad,cross(ax,sd))*140.+3.*tnoise(vec2(al*9.,1.))))*(.85+.3*tnoise(vec2(al*30.,ang*3.)));
    bark=mix(bark,wood,split);
    if(split<.5) nl=normalize(ax*bn.x*.9+tA*bn.y*.9+nl*bn.z);
    // heat: hotter low and in the middle of the stack
    float heat=smoothstep(.7,.05,pp.y)*smoothstep(1.2,.1,abs(pp.x))*(.35+.65*smoothstep(.2,-.6,nl.y));
    float charA=clamp(.02+1.15*heat+.25*(hb-.5)-.25*split,0.,1.);
    g0=vec4(mix(bark,charc,charA)*(1.-.6*crack),5.); g1=vec4(nl,tl); g2=vec4(crack,heat,hb,0.);
    return;
  }
  if(te<tw){   // ---- mantel and Christmas decorations
    vec3 q=ro+rd*te, nx=nrmX(q); vec3 alb;
    if(eid==33){            // garland bulb (emissive; colour and switch-on live): (order hash, kind 0, colour hash)
      int k=garSeg(q.x); float nb=bulbN(k);
      float j=clamp(floor((q.x-GA[k])/(GA[k+1]-GA[k])*nb),0.,nb-1.), bi=float(k)*8.+j;
      g0=vec4(1.,1.,1.,7.); g1=vec4(nx,te); g2=vec4(h11(bi*1.37+.5),0.,h11(bi*7.1+3.),0.);
      return;
    }
    if(eid==20){            // cherry mantel beam (CC0 lacquered_cherry_wood)
      vec2 tuv=abs(nx.z)>.6?q.xy*vec2(.45,.9):abs(nx.y)>.6?q.xz*vec2(.45,.9):q.zy;
      alb=pow(texture(T7,tuv).rgb,vec3(2.2))*2.4;
      alb*=.85+.3*tnoise(q.xy*vec2(3.,40.));
    } else if(eid==32||eid==36){   // pine: needles, red berries, small gold baubles
      float nn=tnoise3(q*45.);
      alb=mix(vec3(.012,.05,.022),vec3(.05,.13,.05),nn)*(.6+.6*tnoise3(q*13.));
      float be=smoothstep(.8,.84,tnoise3(q*21.+5.)), gb=smoothstep(.83,.86,tnoise3(q*13.+11.));
      alb=mix(alb,vec3(.5,.02,.025),be); alb=mix(alb,vec3(.6,.42,.12),gb*(eid==36?1.:.6));
      nx=normalize(nx+.5*(vec3(tnoise3(q*50.),tnoise3(q*50.+3.),tnoise3(q*50.+6.))-.5));
      if(eid==36){   // tiny lights on the wreath
        float bi=floor(fract(atan(q.y-WRC.y,q.x-WRC.x)/TAU)*14.);
        vec3 wb=wreathBulb(bi);
        if(length((q-wb).xy)<.02&&q.z<-.1){ g0=vec4(1.,1.,1.,7.); g1=vec4(nx,te); g2=vec4(h11(bi*3.3+40.),1.,h11(bi*5.7+9.),0.); return; }
      }
    } else if(eid==37){     // red satin bow
      alb=vec3(.5,.02,.03)*(.8+.4*tnoise3(q*30.));
    } else if(eid>=55){     // wicks
      alb=vec3(.02);
    } else if(eid>=50){     // pillar candles: ivory and red wax
      int ci=eid-50;
      alb=(ci==1||ci==4)?vec3(.42,.03,.03):vec3(.78,.7,.56);
      alb*=.9+.15*tnoise3(q*40.);
    } else {                // stockings: knit body, Nordic band, cream heel/toe; fluffy cuff
      int si=eid>=44?eid-44:eid-40; vec4 s=STK[si];
      vec3 base=s.z<.5?vec3(.42,.025,.03):vec3(.03,.17,.06);
      vec3 cream=vec3(.75,.72,.66);
      if(eid>=44){ alb=cream*(.75+.3*tnoise3(q*50.)); }
      else {
        float lx=(q.x-s.x)*s.y;   // toe side positive
        float zz=abs(fract((q.x-s.x)*9.)-.5)*.09;
        float band=step(abs(q.y-2.1-zz),.022)+step(abs(q.y-2.15+zz),.012);
        float toe=step(q.y,1.96)*smoothstep(.1,.16,lx)+step(q.y,1.93)*smoothstep(-.04,-.1,lx);
        alb=mix(base,cream,clamp(band+toe,0.,1.));
        alb*=.85+.15*sin(q.y*300.)*sin(q.x*150.+q.y*10.);
      }
    }
    g0=vec4(alb,6.); g1=vec4(nx,te);
    g2=roomLight(q,nx,eid>=50&&eid<55?eid-50:-1);
    if(eid>=50&&eid<55){ vec4 c=CND[eid-50]; g2.z+=2.5*exp(-(MT+c.z-q.y)*14.); }   // wax glowing under the flame
    return;
  }
  vec3 q=ro+rd*tw;
  if(wid==6){   // ---- outside the firebox
    vec3 alb;
    if(mat==10){
      vec3 ds=dressed(q.xy);
      vec3 tn=texture(T1,q.xy/1.4).rgb*2.-1.;
      if(ds.z>.5){
        float e=.004;
        float hx=(dressed(q.xy+vec2(e,0.)).x-dressed(q.xy-vec2(e,0.)).x)/(2.*e);
        float hy=(dressed(q.xy+vec2(0.,e)).x-dressed(q.xy-vec2(0.,e)).x)/(2.*e);
        vec3 tx=pow(texture(T0,q.xy*.3+ds.y*3.).rgb,vec3(2.2));
        alb=mix(vec3(.4,.34,.27),tx*1.5,.4)*(.75+.4*ds.y)*mix(.4,1.,smoothstep(0.,.008,ds.x));
        n=normalize(vec3(-hx-tn.x*.25,-hy+tn.y*.25,-1.));
      } else {
        alb=pow(texture(T0,q.xy/1.4).rgb,vec3(2.2))*1.25;
        n=normalize(vec3(-tn.x*1.2,tn.y*1.2,-tn.z));
      }
      // smoke stain above the arch, and soot on the stones closest to the opening
      float d=openD(q.xy);
      float soot=exp(-pow(q.x/.75,2.))*smoothstep(1.7,2.15,q.y)*smoothstep(2.45,2.12,q.y)*.8+(1.-smoothstep(0.,.18,d))*.5;
      alb*=1.-clamp(soot*(.7+.5*tnoise(q.xy*6.)),0.,.9);
    } else if(mat==11||mat==12){   // slate hearth: two slabs, ash near the firebox
      vec2 s=mat==11?q.xz:q.xy;
      alb=vec3(.085,.085,.095)*(.7+.6*tnoise(s*2.5))*(.85+.3*tnoise(s*23.));
      alb*=mix(.35,1.,smoothstep(0.,.012,abs(q.x)));
      if(mat==11){ alb=mix(alb,vec3(.16,.15,.14),smoothstep(-.35,0.,q.z)*.6*tnoise(q.xz*9.)); n=normalize(n+vec3(tnoise(s*30.)-.5,0.,tnoise(s*30.+5.)-.5)*.08); }
      else alb*=.7;
    } else if(mat==13){            // wood floor (CC0 lacquered_cherry_wood, darker), boards along z
      float b=floor(q.x/.19);
      alb=pow(texture(T7,vec2(q.z*.35+h11(b)*7.,q.x*.6)).rgb,vec3(2.2))*.9*(.75+.4*h11(b+3.));
      alb*=mix(.3,1.,smoothstep(0.,.01,abs(fract(q.x/.19)-.5)*.19*2.-.003));
    } else {                       // dark green plaster wall
      alb=vec3(.08,.16,.1)*(.75+.45*tnoise(q.xy*3.))*(.9+.2*tnoise(q.xy*31.));
    }
    g0=vec4(alb,6.); g1=vec4(n,tw);
    g2=roomLight(q,n,-1);
    return;
  }
  // ---- firebox interior: CC0 red_brick_03 (walls), burned_ground_01 (bed), stone soffit; soot
  float mort=0.; vec3 alb;
  if(wid==3){
    alb=pow(texture(T4,q.xz*.55).rgb,vec3(2.2))*.9;
    n=normalize(n+vec3(tnoise(q.xz*20.)-.5,0.,tnoise(q.xz*20.+4.)-.5)*.25);
  } else if(wid==4){
    alb=pow(texture(T0,uv).rgb,vec3(2.2))*.5;
  } else {
    vec3 U=normalize(cross(vec3(0,1,0),n))*(wid==1?-1.:1.), V=vec3(0,1,0);
    if(wid==0) U=vec3(1,0,0);
    vec2 tuv=uv/1.7;
    vec3 dif=texture(T5,tuv).rgb;
    vec3 tn=texture(T6,tuv).rgb*2.-1.;
    n=normalize(U*tn.x*1.3+V*tn.y*1.3+n*tn.z);
    dif=pow(dif,vec3(2.2));
    alb=dif*1.5;
    mort=1.-smoothstep(.015,.06,dot(dif,vec3(.3,.5,.2)));
  }
  // soot: darker high up, above the fire and toward the back corners
  float soot=smoothstep(.5,1.4,q.y)*(.75+.25*smoothstep(1.4,.2,abs(q.x)))+.35*smoothstep(.5,1.5,abs(q.x))*(wid<3?1.:0.);
  soot=clamp(soot+.3*(tnoise(uv*6.)-.5)+(wid==4?.6:0.),0.,1.);
  alb=mix(alb,vec3(.022,.016,.013),soot*.95);
  g0=vec4(alb,float(wid)); g1=vec4(n,tw); g2=vec4(0.,0.,0.,mort);
}
// ---- per-frame values
float presence(){ return clamp(XM.x,0.,1.); }
float fireFI(){   // smooth flicker on several time scales (never metronomic); music only adds a little; low in silence
  float act=AX.x, en=AX.y;
  float fk=.06*(tnoise(vec2(T*1.3,1.))-.5)+.09*(tnoise(vec2(T*3.1,5.))-.5)+.05*(tnoise(vec2(T*7.9,9.))-.5);
  return (.9+.3*min(AY.x,1.2)+.15*act)*mix(.8,1.,en)*mix(.68,1.,presence())*(1.+fk*2.);
}
vec2 scr(vec3 P){ vec3 d=P-RO0; return vec2(dot(d,CAM[0]),dot(d,CAM[1]))/dot(d,CAM[2])*1.5; }   // world -> screen
vec2 shimmer(vec2 p){   // heat shimmer above the flames (region and scale from the camera)
  vec2 c0=scr(vec3(0.,1.25,.9)), c1=scr(vec3(0.,2.15,.9)); float k=abs(scr(vec3(1.,1.7,.9)).x-scr(vec3(0.,1.7,.9)).x);
  float h=c1.y-c0.y;
  float shm=smoothstep(c0.y-.15*h,c0.y+.3*h,p.y)*smoothstep(c1.y,c1.y-.3*h,p.y)*smoothstep(1.1*k,.3*k,abs(p.x-c0.x));
  if(shm>0.){   // turbulent refraction: two small noise cells rising at a constant speed (no regular sine ripple)
    vec2 s=p/k; float tt=T*FSPD;
    vec2 d=vec2(tnoise(vec2(s.x*14.,s.y*9.-tt*2.6)),tnoise(vec2(s.x*14.+7.3,s.y*9.-tt*2.6+4.1)))-.5;
    p+=shm*k*d*vec2(.014,.008);
  }
  return p;
}
vec2 gUV(vec2 p){ return p*vec2(.5625,1.)+.5; }    // G-buffer coordinates (960x540, 16:9) of a screen point
vec2 sUV(vec2 p){ return (p*R.y+.5*R)/R; }         // screen-relative layers (FL)
bool baked(){ return textureLod(FG1,vec2(.5,.995),0.).w>0.; }   // the top band is the last one
float grade(vec2 p){ return 1.-.3*dot(p*vec2(.8,1.1),p*vec2(.8,1.1)); }   // soft vignette (with the amber grade)
// per-tongue flame parameters (uniform for the whole frame): x position and height factor (time only)
vec2 tongue(int i,float seed){
  float fi=float(i);
  float cx=-1.0+fi*.33+.05*sin(T*.41+fi*1.7+seed);
  float f=(.5+.32*h11(fi*3.1+seed)+.12*sin(T*.37+fi*2.3+seed)+.08*sin(T*1.31+fi*4.1)+.04*sin(T*3.7+fi*7.))*(1.-.42*abs(cx));
  return vec2(cx,f);
}
// flame height: natural size, the music only adds a little through smoothed values; low flames in silence
float flameHb(float hscale){ return 1.45*(1.+.12*min(AY.x,1.2)+.06*AX.x)*mix(.82,1.,AX.y)*mix(.5,1.,presence())*hscale; }
const float SW_S[7]=float[7](0.,.9092974,-.7568025,-.2794155,.9893582,-.5440211,-.5365729);   // sin(2i)
const float SW_C[7]=float[7](1.,-.4161468,-.6536436,.9601703,-.1455000,-.8390715,.8438540);  // cos(2i)
// flame temperature of one plane (colour: flameCol): cx[7] and height factors hf[7] from tongue()
// all advection phases are T*const (FSPD): the fire never slows, pauses or runs backwards with the music
float flameTmp(vec2 q,float hscale,float seed,float cx[7],float hf[7],float Hb){
  if(q.y<-.05||q.y>2.7||abs(q.x)>1.3) return 0.;     // (|x|>1.3: edge factor below is 0)
  if(q.y>Hb*1.75+.1) return 0.;
  float tt=T*FSPD;
  // domain warp (slow) then fast upward advection: tongues split, curl and shed wisps
  vec2 w=vec2(tnoise(vec2(q.x*1.7+seed,q.y*1.3-tt*1.05))+.5*tnoise(vec2(q.x*3.4,q.y*2.6-tt*1.9)),
              tnoise(vec2(q.x*1.7+5.2+seed,q.y*1.3-tt*1.05+3.))+.5*tnoise(vec2(q.x*3.4+9.,q.y*2.6-tt*1.9)))/1.5-.5;
  float rise=smoothstep(0.,.9,q.y);
  vec2 uq=q+w*vec2(.42,.3)*rise;
  float edge=smoothstep(1.3,.95,abs(q.x));
  float n=fbm(vec2(uq.x*3.4+seed*3.,uq.y*2.1-tt*2.7));
  // tongues rooted on the log stack, heights breathing on several time scales
  float m=0., mw=0.;
  float sa=sin(uq.y*2.3-T*1.6), ca=cos(uq.y*2.3-T*1.6);   // sway: sin(a+2i) = sin a cos 2i + cos a sin 2i
  for(int i=0;i<7;i++){
    float hh=Hb*hf[i], cxi=cx[i];
    float y=uq.y/hh;
    float sway=.07*(sa*SW_C[i]+ca*SW_S[i])*uq.y;
    float wid=(.27+.08*h11(float(i)+seed))*(1.-.78*clamp(y,0.,1.))*(.7+.3*smoothstep(-.1,.3,y));
    float dx=abs(uq.x-cxi-sway)/max(wid,.015);
    m=max(m,clamp(1.-dx,0.,1.)*clamp(1.-y*.7,0.,1.));
    mw=max(mw,clamp(1.-dx*.45,0.,1.)*clamp(1.-y*.42,0.,1.));   // wider halo where wisps may detach
  }
  float hy=q.y/Hb;
  m=max(m,exp(-pow(uq.x/.85,2.))*smoothstep(.75,.05,hy)*.85);      // hot body over the stack
  float tmp=m*1.5+(n-.5)*(.6+.9*hy)*1.15*min(1.,m*2.5)-hy*.15;
  // small detached wisps just above the tongues (orange-yellow, short-lived)
  float n3=tnoise(vec2(uq.x*7.+seed,uq.y*4.5-tt*3.4));
  float wisp=smoothstep(.62,.8,n*.7+n3*.45)*smoothstep(1.45,1.05,hy)*smoothstep(.55,.85,hy)*smoothstep(.0,.35,mw);
  tmp=max(tmp,wisp*.72);
  tmp*=smoothstep(-.02,.16,q.y)*edge;
  return clamp(tmp,0.,1.15);
}
// smoke above the flames (constant upward drift), density 0..1 on the back flame plane
float smokeD(vec2 q,float Hb){   // thin wisps born at the flame tips (Hb), curling and thinning as they rise
  float y0=.55+.6*Hb;
  if(abs(q.x)>1.25||q.y<y0||q.y>2.9) return 0.;
  float tt=T*FSPD;
  float u=tnoise(vec2(q.x*1.6,q.y*.9-tt*.42));                          // slow lateral drift (curl)
  float s=.65*tnoise(vec2(q.x*3.+1.8*u,q.y*1.5-tt*.6))+.35*tnoise(vec2(q.x*6.3+3.+u,q.y*3.2-tt*1.15));
  float r=1.-abs(2.*s-1.);                                               // ridged: thin sheets, not blobs
  float up=(q.y-y0)/(2.9-y0);
  return smoothstep(.45,.9,r)*smoothstep(0.,.18,up)*(1.-smoothstep(.45,1.,up))*smoothstep(1.25,.3,abs(q.x))*(.55+.45*s);
}
// colour ramp: deep red translucent edges -> orange -> yellow -> white core (HDR)
// hy = height on the flame plane / flame height: gases cool as they rise, so the same density reads
// white-yellow at the root, orange in the body and deep red (dim, see-through) at the tips
vec3 flameCol(float t,float hy){
  t=clamp(t,0.,1.15);
  float k=t*(1.1-.5*smoothstep(.05,1.1,hy));                 // colour temperature
  vec3 c=vec3(1.,.27,.035)*smoothstep(.02,.45,k)               // deep red -> orange
        +vec3(0.,.42,.1)*smoothstep(.4,.9,k)                    // -> yellow
        +vec3(0.,.28,.55)*smoothstep(.82,1.18,k);                // -> white core
  float e=k*k*2.5+k*1.3;                                        // emission rises steeply with temperature
  c=c*e+vec3(.06,.09,.32)*smoothstep(.12,0.,hy)*smoothstep(.08,.35,t)*(1.-smoothstep(.55,.95,t))*.5;  // faint blue root
  return c*smoothstep(0.,.1,t);
}
// crackle sparks rising at a constant speed (highs/busy = a few more, faded in/out), one per rising grid cell
vec3 sparkGrid(vec2 q){
  vec3 acc=vec3(0.);
  if(abs(q.x)>1.4||q.y<.2||q.y>3.) return acc;
  float busy=AX.x, hi=AY.y;
  vec2 g=vec2(q.x*5.+.5*sin(q.y*1.7+T*.5),q.y*1.6-T*.75); vec2 id=floor(g), f=fract(g);
  vec2 h=h22(id+31.);
  float dens=.08+.15*hi+.08*busy;
  float on=smoothstep(dens,dens-.04,h.x);
  if(on>0.){
    vec2 sp=vec2(.25+.5*h.y,.3+.4*fract(h.x*7.3));
    float d=length((f-sp)*vec2(.2,.62));
    float fade=smoothstep(1.3,.2,abs(q.x))*smoothstep(3.,.6,q.y);
    float tw=.55+.45*sin(T*(2.+3.*h.y)+h.y*40.)+.35*min(AY.y,1.)*presence()*step(.6,h.y);   // smoothed highs, no raw hat
    acc+=vec3(1.,.5,.14)*fade*tw*on*.00004/(d*d+.00004)*smoothstep(.06,.0,d)*1.3;
  }
  return acc;
}
// kick bursts: ember k of the burst j beats ago (segment pv..pos, burst centre/radius, strength); only with music
bool ember(int j,int k,out vec2 pos,out vec2 pv,out vec2 cen,out float rad,out float a){
  float busy=AX.x;
  float bi=floor(BEAT)-float(j); float age=(BEAT-bi)*.5; float kk=hasKick(bi)*(1.-.5*step(.5,mod(bi,2.)))*(.7+.6*busy)*smoothstep(.2,.6,presence());
  if(kk<=0.) return false;
  vec2 o0=vec2((h11(bi)-.5)*.8,.4);
  cen=o0+vec2(0.,.9*age); rad=.6*age+.15;
  float fk=float(k); vec2 hh=h22(vec2(bi*1.3,fk*7.7));
  vec2 v=vec2((hh.x-.5)*.9,.55+.7*hh.y);
  pos=o0+v*age+vec2(.08*sin(age*3.+fk),-.12*age*age);
  pv=pos-(v-vec2(0.,age))*.025;
  a=kk*exp(-age*1.1);
  return true;
}
// bulb colours: warm white when calm; red, green, gold, blue with more energy
const vec3 WARM=vec3(1.,.6,.27);
vec3 bulbCol(float ch,float ca){
  vec3 pal=ch<.25?vec3(1.,.07,.04):ch<.5?vec3(.12,1.,.18):ch<.75?vec3(1.,.66,.16):vec3(.16,.32,1.);
  return mix(WARM,pal,ca);
}
// live candle flames on the shelf (teardrop + glow; level, flicker and stretch from the music)
vec3 candleFlames(vec2 p,vec3 ro,vec3 rd,float tw,float lvl){
  vec3 acc=vec3(0.);
  float hi=min(AY.y,1.)*presence();
  for(int i=0;i<5;i++){
    vec4 c=CND[i]; float fi=float(i);
    float t=(c.y-ro.z)/rd.z; vec3 h=ro+rd*t;
    float n1=tnoise(vec2(T*(5.+fi*.7),fi*7.)), n2=tnoise(vec2(T*(9.+fi),fi*3.+50.));
    float hgt=.052*(1.+.55*hi+.3*(n1-.5)*(1.+2.*hi));
    vec2 q=h.xy-vec2(c.x,MT+c.z+.012);
    float u=clamp(q.y/hgt,0.,1.);
    q.x-=.012*(n2-.5)*(1.+2.*hi)*u*u;
    float wdt=.014*(1.15-.8*u)+.002;
    float d=length(vec2(q.x/wdt,(q.y-hgt*.35)/(hgt*.62)));
    float core=smoothstep(1.,.25,d), inner=smoothstep(.6,.1,d)*smoothstep(.0,.3,u);
    float fl=(.85+.3*n2)*(1.+.25*hi);
    vec3 col=mix(vec3(1.,.42,.1),vec3(1.,.92,.75),inner)*core*4.5+vec3(1.,.5,.18)*.00025/(dot(q,q)+.00025)*.5;
    acc+=col*fl*(t<tw+.03?1.:0.);
  }
  return acc*lvl;
}
vec3 render(vec2 p){
  if(!baked()) return vec3(0.);   // the first bake (about BAKE_N frames)
  float P=presence(), EN=clamp(GZ.w,0.,1.);
  FI=fireFI();
  float bass=min(AY.x,1.2);
  LP=vec3(0.,.55+.04*bass,.6);
  p=shimmer(p);
  // static surfaces from the G-buffer, lit live
  vec2 uv=gUV(p);
  vec4 g0=textureLod(FG0,uv,0.), g1=textureLod(FG1,uv,0.), g2=textureLod(FG2,uv,0.);
  vec3 ro=RO0, rd=CAM*normalize(vec3(p,1.5));
  vec3 q=ro+rd*g1.w;
  vec3 n=normalize(g1.xyz), alb=g0.rgb, col;
  vec4 fl=textureLod(FL,sUV(p),0.);
  // coals: keep glowing in silence; brighter and redder with the (smoothed) bass
  float FIc=.7+.3*FI;
  vec3 coal=mix(vec3(1.,.3,.05),vec3(1.,.14,.02),.7*bass)*(1.+.6*bass);
  float candle=mix(.12,1.,P);                            // candles nearly out in silence
  float cfl=.92+.16*tnoise(vec2(T*6.,7.))*(1.+AY.y*P);
  if(g0.w<4.5){
    col=alb*(fireLight(q,n)*(1.-.5*g2.w)+vec3(.02,.012,.01));
    if(g0.w>2.5&&g0.w<3.5){   // hearth embers
      // ember bed: a coal mosaic whose heat breathes slowly (drifting noise, constant speed), hotter under
      // the centre of the stack, coloured by temperature (dark red rim -> orange -> yellow), with tiny bright specks
      float r=length((q.xz-vec2(0.,.45))*vec2(.75,1.15));
      vec2 cg=q.xz*14.; float cn=tnoise(cg)*.6+tnoise(cg*2.3)*.4;
      float pul=tnoise(q.xz*2.6+vec2(T*.11,-T*.07));                   // slow breathing, ~5-10 s
      float hot=smoothstep(1.3,.15,r)*(.6+.7*pul)*(.88+.12*bass);
      float dark=1.-smoothstep(.02,.12,dot(alb,vec3(.3,.5,.2)));        // embers glow in the dark, charred bits
      float ht=smoothstep(.38,.75,cn)*(.55+.8*dark)*hot*1.25;                 // ember temperature 0..~1.3
      vec3 ec=vec3(1.,.16,.02)*smoothstep(0.,.35,ht)+vec3(0.,.3,.05)*smoothstep(.35,.9,ht)+vec3(0.,.15,.12)*smoothstep(.9,1.3,ht);
      vec2 sc=floor(q.xz*38.); float hs=h21(sc);                         // specks: ~6% of tiny cells, slow twinkle
      vec2 sf=fract(q.xz*38.)-.5;
      float spk=step(.94,hs)*smoothstep(.4,.05,length(sf))*(.6+.4*sin(T*(.8+1.7*h21(sc+7.))+hs*60.))*smoothstep(1.2,.2,r);
      col+=ec*ht*(.35+ht)*FIc*2.6+vec3(1.,.62,.25)*spk*FIc*2.4*(.6+.4*pul)
          +vec3(1.,.3,.06)*smoothstep(1.2,0.,r)*FIc*(.25+.15*pul);   // soft under-glow
    } else {                  // smoke over the walls: a little darker, faintly fire-lit
      col=col*(1.-.5*fl.z)+vec3(.55,.4,.3)*fl.z*.08*FI;
    }
  } else if(g0.w<5.5){        // logs: char cracks glow, flickering per block
    float crack=g2.x, heat=g2.y, hb=g2.z;
    float twk=.8+.25*sin(T*1.3+hb*20.)+.25*sin(T*3.1+hb*9.)*AY.y*2.+.35*AY.y*step(.6,hb);
    vec3 em=coal*crack*heat*FIc*1.6*twk+vec3(1.,.25,.04)*heat*heat*FIc*.12*(1.-crack);
    col=alb*(fireLight(q,n)*.45+.02)+em;
  } else if(g0.w<6.5){        // room: baked fire light (soft swell with GZ.w), bulb and candle light, faint cool fill
    float ca=smoothstep(.25,.7,EN);
    vec3 bl=g2.y*smoothstep(.05,.8,P)*mix(WARM,vec3(.62,.5,.4),ca);
    col=alb*(g2.x*FI*(1.+.35*EN)*vec3(1.,.55,.25)+bl+g2.z*vec3(1.,.6,.28)*candle*cfl+vec3(.02,.02,.026)*g2.w);
  } else {                    // bulbs: on one by one with the music presence, coloured with energy
    float th=.05+.75*g2.x, on=smoothstep(th,th+.06,P);
    float ca=smoothstep(.25,.7,EN);
    col=bulbCol(g2.z,ca)*on*(4.5-.8*g2.y)*(.9+.1*sin(T*1.1+g2.z*40.))+vec3(.05,.04,.03)*(1.-on)*FI;
  }
  // live candle flames (only where the candles are on screen)
  { vec2 ca=scr(vec3(2.2,MT+.15,-.2)), cb=scr(vec3(2.75,MT+.5,-.2));   // (only where the candles are on screen)
    if(abs(p.x)>min(abs(ca.x),abs(cb.x))&&abs(p.x)<max(abs(ca.x),abs(cb.x))&&p.y>ca.y&&p.y<cb.y) col+=candleFlames(p,ro,rd,g1.w,candle); }
  // flames (two planes through the stack) and crackle sparks; kick embers: fireEmber draw
  float tw=g1.w, t0=(.98-ro.z)/rd.z, t1=(.45-ro.z)/rd.z;
  float tol=(g0.w>4.5&&g0.w<5.5)?.5:0.;   // sparks may pass in front of the logs only
  { float v0=t0<tw?1.:0., v1=t1<tw?1.:0.;
    float hy0=((ro+rd*t0).y-.1)/flameHb(1.), hy1=((ro+rd*t1).y-.1)/flameHb(.55);
    float veil=smoothstep(.35,1.1,fl.x*v0+fl.y*v1*.8);            // thin flame: logs/back wall show through
    col=col*(1.-.3*veil)+flameCol(fl.x,hy0)*FI*1.6*v0+flameCol(fl.y,hy1)*FI*1.35*v1; }
  col+=sparkGrid((ro+rd*t1).xy)*FI*smoothstep(.2,.6,P)*(t1<tw+tol?1.:0.);
  // warm haze in front of the fire, amber grade and a soft vignette
  { vec2 hc=scr(vec3(0.,.6,.6)); float k=abs(scr(vec3(1.,.6,.6)).x-hc.x); col+=vec3(1.,.4,.1)*FI*.04*exp(-length((p-hc)*vec2(1.,1.4))*1.3/k); }
  col*=vec3(1.06,.96,.84);
  col*=grade(p);
  return col;
}
// ---- draws: bake counter + band bake (layers FP, FG0..FG2), flames + smoke (FL), kick embers (sprites)
#ifdef VERT
flat out vec4 vF0,vF1,vF2,vF3,vG0,vG1,vG2,vG3;   // flame planes 0 / 1: tongue cx (7), height factors (7), -, Hb
flat out int vK;
vec4 quadPos(int vid){ return vec4(vec2(vid&1,vid>>1)*2.-1.,0.,1.); }
// counter = 0 on a reset, but only if a finished bake was lost: new layers start at 0 anyway, and a time jump or a
// render-scale change (FL resized) keeps the fixed-size G-buffer, so no re-bake (it would cost 16 heavier frames)
void fireBakeResetVS(int vid,int iid){
  bool lost=texelFetch(FP,ivec2(0),0).r*255.>BAKE_N+.5&&textureLod(FG1,vec2(.5,.995),0.).w<=0.;
  gl_Position=LRESET>.5&&lost?quadPos(vid):vec4(2.,2.,2.,1.);
}
// the app streams the texture maps in after the mode starts: the bake waits until all of them are there
// (an unbound unit samples as black), so no band is ever baked without its textures
bool texReady(){
  float m=min(min(dot(textureLod(T0,vec2(.5),0.).rgb,vec3(1.)),dot(textureLod(T1,vec2(.5),0.).rgb,vec3(1.))),
              min(dot(textureLod(T2,vec2(.5),0.).rgb,vec3(1.)),dot(textureLod(T3,vec2(.5),0.).rgb,vec3(1.))));
  m=min(m,min(min(dot(textureLod(T4,vec2(.5),0.).rgb,vec3(1.)),dot(textureLod(T5,vec2(.5),0.).rgb,vec3(1.))),
              min(dot(textureLod(T6,vec2(.5),0.).rgb,vec3(1.)),dot(textureLod(T7,vec2(.5),0.).rgb,vec3(1.)))));
  return m>.003;
}
void fireBakeCountVS(int vid,int iid){ gl_Position=texReady()?quadPos(vid):vec4(2.,2.,2.,1.); }   // +1/255 per frame once textures are in
void fireBakeVS(int vid,int iid){            // band k = frames since the reset - 1, bottom to top
  float k=floor(texelFetch(FP,ivec2(0),0).r*255.+.5)-1.;
  if(k<0.||k>=BAKE_N){ gl_Position=vec4(2.,2.,2.,1.); return; }
  vec2 c=vec2(vid&1,vid>>1);
  gl_Position=vec4(c.x*2.-1.,(k+c.y)/BAKE_N*2.-1.,0.,1.);
}
vec4 projPlane(vec3 P,vec3 ro){   // screen position -> clip (w=1; fragments recompute their ray)
  mat3 cm=CAM; vec3 d=P-ro; vec3 l=vec3(dot(d,cm[0]),dot(d,cm[1]),dot(d,cm[2]));
  vec2 pp=l.xy/l.z*1.5;
  return vec4(pp.x*2.*R.y/R.x,pp.y*2.,0.,1.);
}
void fireFlameVS(int vid,int iid){            // one quad over the whole FL layer
  float Hb=flameHb(1.), Hb1=flameHb(.55), cx[7], hf[7];
  for(int i=0;i<7;i++){ vec2 t=tongue(i,0.); cx[i]=t.x; hf[i]=t.y; }
  vF0=vec4(cx[0],cx[1],cx[2],cx[3]); vF1=vec4(cx[4],cx[5],cx[6],hf[0]); vF2=vec4(hf[1],hf[2],hf[3],hf[4]); vF3=vec4(hf[5],hf[6],0.,Hb);
  for(int i=0;i<7;i++){ vec2 t=tongue(i,3.7); cx[i]=t.x; hf[i]=t.y; }
  vG0=vec4(cx[0],cx[1],cx[2],cx[3]); vG1=vec4(cx[4],cx[5],cx[6],hf[0]); vG2=vec4(hf[1],hf[2],hf[3],hf[4]); vG3=vec4(hf[5],hf[6],0.,Hb1);
  vK=0;
  gl_Position=quadPos(vid);
}
void fireEmberVS(int vid,int iid){
  vec2 pos,pv,cen; float rad,a; vK=iid;
  if(!ember(iid>>3,iid&7,pos,pv,cen,rad,a)){ gl_Position=vec4(2.,2.,2.,1.); return; }
  vF3=vec4(0.,0.,fireFI(),0.);
  vec2 lo=min(pos,pv)-.12, hi=max(pos,pv)+.12;      // glow radius kept (beyond it the glow is < 1/1000)
  vec2 c=vec2(vid&1,vid>>1);
  gl_Position=projPlane(vec3(mix(lo,hi,c),.45),RO0);
}
#endif
#ifdef GEOM_FS
flat in vec4 vF0,vF1,vF2,vF3,vG0,vG1,vG2,vG3;
flat in int vK;
#ifdef MRT
layout(location=1) out vec4 o1;
layout(location=2) out vec4 o2;
#endif
vec4 fireBakeResetFS(){ return vec4(0.); }
vec4 fireBakeCountFS(){ return vec4(1./255.,0.,0.,0.); }
vec4 fireBakeFS(){                             // FG0 (+ FG1, FG2 through o1, o2)
  vec4 a,b,c; sceneG((gl_FragCoord.xy-.5*R)/R.y,a,b,c);
#ifdef MRT
  o1=b; o2=c;
#endif
  return a;
}
vec3 planeHit(vec2 p,float zp,out float t){
  vec3 ro=RO0, rd=CAM*normalize(vec3(p,1.5));
  t=(zp-ro.z)/rd.z; return ro+rd*t;
}
vec4 fireFlameFS(){                            // layer FL (R = layer size): temperature of both planes, smoke
  vec2 p=(gl_FragCoord.xy-.5*R)/R.y; float t;
  float cx[7]=float[7](vF0.x,vF0.y,vF0.z,vF0.w,vF1.x,vF1.y,vF1.z), hf[7]=float[7](vF1.w,vF2.x,vF2.y,vF2.z,vF2.w,vF3.x,vF3.y);
  vec3 h=planeHit(p,.98,t);
  float a=flameTmp(vec2(h.x,h.y-.1),1.,0.,cx,hf,vF3.w);
  float s=smokeD(h.xy,vF3.w);
  cx=float[7](vG0.x,vG0.y,vG0.z,vG0.w,vG1.x,vG1.y,vG1.z); hf=float[7](vG1.w,vG2.x,vG2.y,vG2.z,vG2.w,vG3.x,vG3.y);
  h=planeHit(p,.45,t);
  float b=flameTmp(vec2(h.x,h.y-.1),.55,3.7,cx,hf,vG3.w);
  return vec4(a,b,s,1.);
}
vec4 fireEmberFS(){
  vec2 p=shimmer((gl_FragCoord.xy-.5*R)/R.y);
  float t; vec3 h=planeHit(p,.45,t); vec2 q=h.xy;
  vec2 pos,pv,cen; float rad,a;
  if(abs(q.x)>1.4||q.y<.2||q.y>3.||!ember(vK>>3,vK&7,pos,pv,cen,rad,a)||length(q-cen)>rad) return vec4(0.);
  vec2 pa=q-pv, ba=pos-pv; float d=length(pa-ba*clamp(dot(pa,ba)/dot(ba,ba),0.,1.));
  vec3 c=a*vec3(1.,.55,.18)*.00002/(d*d+.000012)*.8*vF3.z;
  vec2 gu=gUV(p); float tw=textureLod(FG1,gu,0.).w, wd=textureLod(FG0,gu,0.).w;
  float tol=(wd>4.5&&wd<5.5)?.5:0.;            // in front of the logs only, never over the room
  return vec4(c*(t<tw+tol?1.:0.)*vec3(1.06,.96,.84)*grade(p),1.);
}
#endif
