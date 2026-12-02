
// Reacts to the music: the travel speed and the swirl follow the energy, kicks and bass (LA.x = travel,
// LA.y = swirl angle, integrated in JS: SW below / StarSwirlLogic in the app); kicks also stretch the trails
// outward (stronger feedback zoom) and brighten the stars, hats make a few stars sparkle, the nebula's two
// spiral arms turn with the swirl and brighten with the energy, the core pulses on the beat, and big moments
// bring a colour burst (half of the stars swing to the opposite hue) and a ring of light from the core.
// big moment envelope: AX.z (exp(-age*.5) since the last drop) with a .6 s eased attack (no snap)
float bigAmt(){ float a=-2.*log(max(AX.z,1e-4)); return AX.z*smoothstep(0.,.6,a); }
vec3 fbPass(vec2 p){
  vec2 q=p*fsPow(.985-.016*K-.008*AX.z); q=rot((.006+.004*B)*FS)*q;
  vec3 c=tex(q)*fsPow(.80);
  // (the stars are added right after this pass by the "fb" sprite draw starVS/starFS)
  return c;
}
// Stars as instanced sprites drawn additively into the new feedback buffer after fbPass (same
// maths as the old per-pixel loop over 8 depth layers of a rotating star grid): one instance per
// grid cell (58x58 cells x 8 layers); empty cells (72%) and off-screen cells are culled in the
// vertex shader; each quad is the star's own cell (the old loop only lit pixels inside the cell),
// trimmed to 48 star sizes around the star (the glow beyond adds < .0005 per frame).
const int SN=29, SG=58;                     // cell index range [-29,28]: densest layer (sc6=28) at 16:9
#ifdef VERT
flat out vec2 vS; flat out float vZ; flat out vec3 vC;
void starVS(int vid,int iid){                // 4-vertex strip per instance
  gl_Position=vec4(2.,2.,2.,1.);             // culled unless it is a visible star
  int L=iid/(SG*SG), ci=iid-L*SG*SG;
  float fl=float(L);
  float z=fract(fl/8.+LA.x+.02*sin(T*.5));
  float depth=mix(4.,.15,z);
  float sc6=depth*7.;
  vec2 id=vec2(ci%SG-SN,ci/SG-SN);
  float tw=h21(id+fl*7.);
  if(tw<.72) return;                         // empty cell
  vec2 off=h22(id+fl*31.)-.5;
  vec2 sc=id+.5+off*.7;                      // star centre (cell units)
  float size=.0012+.0035*z*z;
  float E=48.*size*sc6;
  mat2 M=rot(depth*(.7+.25*AX.y)+LA.y+fl);   // sp = M*p*sc6 (the spiral winds tighter with the energy)
  vec2 ps=(sc*M)/sc6;                        // star centre on screen (p units)
  vec2 hb=vec2(.5*R.x/R.y,.5)+min(E,1.)*1.415/sc6;
  if(abs(ps.x)>hb.x||abs(ps.y)>hb.y) return; // off screen
  vec2 lo=max(sc-E,id), hi=min(sc+E,id+1.);  // quad: the cell, trimmed around the star
  vec2 pp=(mix(lo,hi,vec2(vid&1,vid>>1))*M)/sc6;
  float fade=smoothstep(0.,.25,z)*smoothstep(1.,.9,z);
  float hu=driftHue(.6,.29), bg=bigAmt();
  vec3 tnt=hsv(hu,.45,1.);
  vec3 col=mix(vec3(.75,.85,1.),tnt,h21(id+3.));
  col=mix(col,hsv(fract(hu+.4+.2*h21(id+9.)),.7,1.),bg*step(.5,h21(id+5.)));   // big moment: colour burst
  float spk=1.+2.5*HT*step(.93,h21(id+fl*5.+floor(T*7.)));                       // hats: a few stars sparkle
  vS=ps; vZ=size;
  vC=col*.35*(1.+HT*.6+B*.5+K*.6+.5*bg)*spk*fade;
  gl_Position=vec4(pp.x*2.*R.y/R.x,pp.y*2.,0.,1.);
}
#endif
#ifdef GEOM_FS
flat in vec2 vS; flat in float vZ; flat in vec3 vC;
vec4 starFS(){
  vec2 p=(gl_FragCoord.xy-.5*R)/R.y;
  return vec4(fsGain(.80)*vC*glow(length(p-vS),vZ),0.);
}
#endif
// nebula noise: the first 3 octaves of fbm(); octaves 4-5 (<0.002 of colour) replaced by their mean
float nebFbm(vec2 p){float a=.5,s=0.;for(int i=0;i<3;i++){s+=a*vnoise(p);p=mat2(1.6,1.2,-1.2,1.6)*p+vec2(1.7,9.2);a*=.5;}return s+.046875;}
uniform sampler2D NEBL;   // layer: nebula noise in polar coordinates (a in [-pi,pi], r in [0,.9])
// NEBL layer pass (512x128, every frame): the nebula noise once per polar texel instead of per pixel;
// g = the two spiral arms turning with the swirl (squared)
vec4 nebLayer(vec2 fc){
  float a=fc.x/R.x*TAU-PI, r=fc.y/R.y*.9;
  float arm=.5+.5*cos(2.*a-r*7.+LA.y*1.3);
  // the noise is read on a circle (radius 1.5, turned by r and T as the old a*1.5+r*4.-T*.2 did), so the two ends
  // of the angle meet: a straight noise input made a seam line from the centre along the negative x axis
  float ta=a+(r*4.-T*.2)/1.5;
  return vec4(nebFbm(vec2(cos(ta),sin(ta))*1.5+vec2(0.,r*3.-T*.1)),arm*arm,0.,1.);
}
vec3 compPass(vec2 p){
  vec3 c=texture(P,toUV(p)).rgb;
  float r=length(p);
  if(r<.9){                                 // the nebula is zero beyond r=.9
    float a=atan(p.y,p.x);
    vec2 nl=textureLod(NEBL,vec2((a+PI)/TAU,r/.9),0.).rg;   // r = nebula noise (seamless in a), g = arms
    vec3 neb=mix(vec3(.03,.01,.08),vec3(.02,.07,.16),nl.r)*smoothstep(.9,.1,r)*.6;
    neb*=.55+(.5+.7*AX.y)*nl.g*1.6;                          // two spiral arms, brighter with the energy
    c+=neb*(.6+.4*M+.4*S);
  }
  // LB = (hsv(driftHue(.6,.29),.4,1.), big moment amount), LC = (hsv(fract(driftHue(.6,.29)+.4),.6,1.), -):
  // per-frame colours from SW / StarSwirlLogic; big moment = AX.z with a .6 s eased attack (as bigAmt())
  float bg=LB.w;
  if(r<.25)                                                  // core pulses on the beat (< 1e-4 beyond .25)
    c+=mix(vec3(.7,.85,1.),LB.rgb,.3)*exp(-r*r*400./(1.+.6*K+.15*B))*(.42+.18*K+.1*B);
  if(K+bg>.004 && r<.6) c+=LB.rgb*exp(-r*r*30.)*.05*(K+bg);  // soft halo on kicks and big moments (< 2e-5 beyond .6)
  if(bg>.004){                                               // big moment: a ring of light leaves the core
    float dr=r-.05+log(max(AX.z,1e-4));                      // (radius .05 + .5 * age since the drop)
    if(abs(dr)<.3) c+=LC.rgb*glow(dr,.015)*.5*bg;            // (< 1/255 beyond .3)
  }
  return c;
}