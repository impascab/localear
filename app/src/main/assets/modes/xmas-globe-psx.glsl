// ---------------- Snow Globe (PS1 style) ----------------
// The Snow Globe rebuilt as a deliberate PlayStation-1 era scene, cheap enough for a Mali-G52 TV:
// rasterised low-poly meshes instead of ray marching, rendered at a quarter of the output size
// (480x270 at 1080p) and shown with nearest upscaling, 15-bit colour and the PS1 GPU's 4x4 ordered
// dither (post: POST_PSX in template.html).
//   * the static scene (cabin, pines, snowman, lamppost, bridge, presents, ground with the frozen pond,
//     stand, table, candle) is one attribute-less draw: vertices come from a "mesh in a texture"
//     (T0 = assets/psx_globe_mesh_mtx1.png, format in docs/cleanroom/models/tools/meshtex.mjs) fetched
//     with texelFetch(gl_VertexID)
//   * PS1 look: vertices snapped to the internal pixel grid (R = the composite size, 480x270 at 1080p), affine (not
//     perspective-correct) texture coordinates, nearest-sampled 64x64 16-grey detail tiles (T1),
//     per-vertex (Gouraud) lighting: cool moonlight, warm window and lamp lights, candle outside
//   * snow = instanced square sprites; the glass = a low-poly sphere drawn additively (rim, room
//     reflection, frost on the bass, a window glint); the room = a once-baked, graded low-res version of
//     the Poly Haven HDRI (layer RM) looked up per pixel with nearest filtering
// Music presence MP = XM.x (ChristmasLogic: 0 without music, rises ~1.5 s / falls ~3 s). Without music the globe
// sleeps: house dark but for an ember (no window patches), roof/tree lights, star, wreath, lanterns and lamp post off,
// a few flakes drifting, no smoke, nobody at the windows, the owl asleep, the room candles low, a darker cool-blue night.
// Awake, each part follows its own part of the music, measured relative to the song (ChristmasLogic.GlobeFx /
// SongRange; no tilt or shake):
//   * bass: the fire inside the cabin (window panes, light spill, window patches on the snow, GZ.y, bass only); a smoke
//     puff per kick, a wisp to a big puff with the kick's bass (XPA/XPB ages, XSA/XSB strengths); strong kicks thump
//     the snow down for a moment and pulse the lanterns + lamp post (XQ.x)
//   * highs (XQ.y): a share of the flakes sparkles, the tree-top star shimmers and flares, frost glints run along the
//     glass rim, ornaments glint; the room candles flicker with the highs only (GZ.z)
//   * busy (onset density): snow density, fall speed and swirl (GX.x/z/y); light chase speed (GZ.x) and amount (GZ.w;
//     on very calm music the lights only breathe); colour mood (XQ.z: warm white when calm, red/green/gold/blue when
//     busy); how many light groups are on: star, tree and windows with any music (XN.x/y/w), the roof lights
//     (XN.z), the door wreath (XM.w) and the lanterns + lamp post (XM.y) only as the music gets busier
//   * volume (song-relative) and busy: overall light level (XQ.w): soft parts give a dim, slow globe
//   * between songs (ChristmasLogic round 2, from the analyser's band balance, tone, onset tempo and pre-gain volume):
//     the bass / treble balance (XT.x / XT.y, folded into GZ.y, XQ.x, XQ.y on the CPU) widens the fire / sparkle
//     range; tone (XT.z) leans the bulb palette warm amber/red (mellow) or crisp cool white/blue (bright); volume
//     (XT.w) brightens the moonlight and the room and makes the chimney smoke thin and low or thick and tall; the
//     tempo scales the chase, fall and swirl speeds (CPU); calm/quiet gives a few big lazy flakes, intense a blizzard
//   * big moments: a shooting star (XS.x age, XS.y direction; instance 9 of the snow draw, one streak); snare hits bob
//     the snowman's hat (XS.z), hi-hats make the owl blink and turn its head a little (XS.w, signed)
//   * the path lanterns light one per bar (EV.y, fading in over EV.x) and all restart every 8 bars
// Scene life: a figure passes a window now and then (its shadow crosses the window patch on the snow), an owl on a
// pine branch turns its head, snow falls behind the room's window. Camera: globeCam (same calm orbit as xmas-globe).
// Techniques (not code) after: psx-spx GPU docs (dither matrix, no perspective correction); vertex
// snapping and affine mapping as in MenacingMecha/godot-psx-style-demo and dsoft20/psx_retroshader
// (both MIT) - re-implemented here for GLSL ES 3.0 (uv*w / w instead of noperspective). See CREDITS.md.
uniform sampler2D RM;            // layer (re-baked every 90 frames, so it picks up the HDRI once the app has uploaded it): room equirect (x = azimuth, y = sin(elevation)), rgb*0.5, a = light mask
#define GR 5.
#define MTX_B 24.                // mesh cube half-size (scene.json "bound")
const vec3 CANDLE=vec3(5.6,-2.9,3.6);
const vec3 LAMP=vec3(.95,.24,-.8);
const vec3 TREE0=vec3(-1.35,.2,.55);
const vec3 CHIM=vec3(.35,.72,-.25);      // chimney top
const vec3 MUG=vec3(-6.58,-.78,3.8);     // top of the cocoa mug on the table (psx/build-scene.mjs)
const vec3 MOON=vec3(0.,.4825,-.8759);   // normalize(0,.55,-1)
// v2 scene points: psx/build-scene.mjs prints them (scene.json "lanterns", "owlHeadPivot", "path"); keep in step
const vec3 LANT[8]=vec3[8](vec3(-.067,-.39,-.951),vec3(.524,-.394,-.943),vec3(.977,-.538,-1.341),vec3(1.565,-.637,-1.22),
  vec3(1.955,-.722,-.993),vec3(1.958,-.642,-.399),vec3(2.367,-.721,.04),vec3(2.323,-.739,.629));   // lantern glass centres
const vec2 PATHP[7]=vec2[7](vec2(-.25,-.68),vec2(.25,-1.),vec2(.95,-1.2),vec2(1.55,-1.35),vec2(2.,-.7),vec2(2.25,.1),vec2(2.5,.72));
const vec3 OWLP=vec3(1.7612,.0323,-1.1322);   // owl head pivot
// cabin windows: outer-face centres, outward normals (xz), half-size .1 x .125; the fire light inside casts them on the snow
const vec3 WINC[5]=vec3[5](vec3(.25,-.12,-.575),vec3(-.25,-.12,.575),vec3(.25,-.12,.575),vec3(.575,-.12,-.25),vec3(-.575,-.12,-.25));
const vec2 WINN[5]=vec2[5](vec2(0.,-1.),vec2(0.,1.),vec2(0.,1.),vec2(1.,0.),vec2(-1.,0.));
const vec3 WLIGHT=vec3(0.,.48,0.);
// beat pulse: quick (but not instant) rise on each beat, ~0.3 s decay
float beatPulse(){ float f=fract(BEAT); return BEAT>0.?smoothstep(0.,.06,f)*exp(-f*3.):0.; }
#define MP clamp(XM.x,0.,1.)
// switch-on levels (ChristmasLogic.GlobeFx.stage): all 0 without music, on in this order as it comes in
#define ST_STAR XN.x
#define ST_TREE XN.y
#define ST_ROOF XN.z
#define ST_WIN XN.w
#define ST_LANT XM.y
#define ST_WREATH XM.w
#define WARMTH XM.z
#define THUMP XQ.x          // bass thump on strong kicks 0..1
#define HIGHS XQ.y          // highs 0..1
#define MOOD XQ.z           // colour mood: 0 warm white .. 1 full colours
#define DIM XQ.w            // light level .2..1 (soft music = dim)
#define TONE XT.z           // 0 warm, mellow .. 1 crisp, bright
#define VOL XT.w            // volume before the auto gain 0..1
#define HATBOB XS.z         // snowman hat bob 0..1
#define OWL XS.w            // owl: |x| blink, sign = head turn direction
const vec3 SNOWMAN=vec3(-.78,0.,-.95);   // snowman position (xz); its hat is above y .06 (psx/build-scene.mjs)
const vec3 WREATH=vec3(-.25,-.18,-.6);   // door wreath centre (psx/build-scene.mjs: door x, Y0+.24, doorZ-.03)
// calm bulbs: warm amber for mellow songs, cool white for bright ones
#define WARMW mix(vec3(1.,.6,.28),vec3(.82,.9,1.),TONE)
// tone tint of a coloured light: warmer (amber/red) or crisper (cool white/blue)
vec3 toneTint(vec3 c){ return mix(c*vec3(1.1,.82,.55),c*vec3(.8,.95,1.15),TONE); }
// light group brightness with the music's level: dimmer for soft music
float lvl(){ return .25+.75*DIM; }
// string light brightness: beat pulse + chase wave when busy (GZ.w), a slow breath when calm
float bulbI(float bp,float ch,float ph){ return .25+1.9*bp+1.1*smoothstep(.5,.95,ch)*GZ.w+.45*(1.-GZ.w)*(.5+.5*sin(T*1.1+ph)); }
// one light of a group: the group's lights come on one after another while its level rises (off = 0..1)
float lightOn(float level,float off){ return smoothstep(off*.6,off*.6+.4,level); }
// night tint: a darker cool blue without music, the normal warm look with it
vec3 nightTint(){ return mix(vec3(.5,.56,.8),vec3(1.),WARMTH); }
// the room around the globe sleeps too: ~40% bright without music (backdrop, its reflections, the table's warm fill)
float roomWake(){ return mix(.38,1.,MP); }
// fire inside the cabin: bass envelope (GZ.y, a low .15 ember without music); flickers only with music
float fireGlow(){ return GZ.y*(1.+MP*.35*(tnoise(vec2(T*(3.+4.*GZ.y),2.))-.5)); }
// path lanterns: one more lights on every bar, all restart every 8 bars (without music: all dim)
float lanternBar(int i){
  float n=mod(EV.y,8.), b=EV.x, fi=float(i);
  if(fi<n) return 1.;
  if(n==0.) return fi==0.?max(smoothstep(0.,.5,b),1.-smoothstep(0.,1.2,b)):1.-smoothstep(0.,1.2,b);
  return fi==n?smoothstep(0.,.5,b):0.;
}
float lanternLit(int i){ return lanternBar(i)*(.85+.15*tnoise(vec2(T*3.,float(i)*7.)))*lightOn(ST_LANT,float(i)/7.)*(1.+.9*THUMP)*lvl(); }   // off without music; pulse on bass hits
// a figure walks past one of the windows every 11 s: (window index or -1, offset along the pane in m)
vec2 figure(){
  float k=floor(T/11.), lt=T-k*11.;
  if(lt>3.5||MP<.5) return vec2(-1.,0.);   // nobody walks about without music
  float dir=h11(k*5.1+.7)<.5?-1.:1.;
  return vec2(floor(h11(k*3.7+1.3)*5.),dir*mix(-.2,.2,lt/3.5));
}
// silhouette coverage in pane coordinates m (m along the window tangent, up from the centre), figure at fx
float figOcc(vec2 m,float fx){
  vec2 q=m-vec2(fx,.003*sin(fx*90.));
  float head=length((q-vec2(0.,.045))/vec2(1.,1.15))-.03;
  vec2 b=abs(q-vec2(0.,-.07))-vec2(.048,.06); float body=length(max(b,0.))+min(max(b.x,b.y),0.)-.014;
  return smoothstep(.003,-.003,min(head,body));
}
// owl head: turns to a new direction every per s (sometimes straight ahead), quick owl-like turn
float owlAng(float per){
  float k=floor(T/per), lt=T-k*per;
  float a0=(h11(k+.37-1.)-.5)*2.6*step(.35,h11((k-1.)*1.9+.1)), a1=(h11(k+.37)-.5)*2.6*step(.35,h11(k*1.9+.1));
  return mix(a0,a1,smoothstep(0.,.45,lt));
}
float owlTurn(){ return (owlAng(5.5)+.35*OWL)*smoothstep(.3,.7,MP); }   // asleep (head forward, eyes shut) without music; hi-hats turn it a little
float camFoc(){ return mix(1.25,1.6,smoothstep(4.6,6.,length(CA.xyz))); }
vec3 srgb2lin(vec3 c){ return c*c*(c*.3+.7); }   // cheap ~pow 2.2
// room backdrop lookup (nearest)
vec4 roomTexel(vec3 d){
  ivec2 s=textureSize(RM,0);
  float az=atan(d.z,d.x);
  ivec2 c=ivec2(int((az/TAU+.5)*float(s.x))%s.x, clamp(int((d.y*.5+.5)*float(s.y)),0,s.y-1));
  return texelFetch(RM,c,0);
}
vec3 roomCol(vec3 d){ return roomTexel(d).rgb*2.*roomWake(); }   // reflections dim with the sleeping room

#ifdef VERT
// ---------------- vertex stage ----------------
out vec3 vC;          // Gouraud colour (lit, emissive added)
out vec3 vAdd;        // added after the texture (table fog into the room, lacquer gloss)
out vec3 vUVw;        // affine detail uv: (uv*w, w)
flat out int vTile;   // detail tile 0..4 (grey, modulates), 5..7 (colour), -1 none, -2 flame, -3 smoke/steam, -4 window pane, -5 lantern halo
out vec3 vP;          // world position (window panes, ground near the cabin)
flat out int vFx;     // 1: ground near the cabin (window patches, trodden path, lantern pools)
// projection with PS1-style vertex snapping: clip.xy snapped to the internal pixel grid (the PS1 rasterised
// from integer screen coordinates). A coarser grid (2/3 of the pixel grid) was tried first: its 6-output-pixel
// jumps made the slow orbit read as a low frame rate.
vec4 projectPSX(vec3 p,bool snap){
  vec3 q=(p-CA.xyz)*camMat(CA.xyz,CB.xyz,0.);
  float f=camFoc(), n=.03, fa=90.;
  vec4 c=vec4(q.x*f*2.*R.y/R.x, q.y*f*2., (q.z*(fa+n)-2.*fa*n)/(fa-n), q.z);
  if(snap&&c.w>.05){ vec2 G=R; vec2 s=floor((c.xy/c.w*.5+.5)*G+.5)/G*2.-1.; c.xy=s*c.w; }
  return c;
}
vec4 projectPSX(vec3 p){ return projectPSX(p,true); }
vec3 mtxTexel(int slot,int k){ int i=slot*4+k; return texelFetch(T0,ivec2(i&1023,i>>10),0).rgb; }
vec3 octDecode(vec2 e){ e=e*2.-1.; vec3 n=vec3(e,1.-abs(e.x)-abs(e.y)); float t=max(-n.z,0.); n.xy+=vec2(n.x>=0.?-t:t,n.y>=0.?-t:t); return normalize(n); }
float flicker(){ return .84+.14*(tnoise(vec2(T*1.9,1.))-.5)*2.+.06*(tnoise(vec2(T*5.3,4.))-.5)*2.; }
// warm light from a window: emitted outward through the pane
vec3 winL(vec3 p,vec3 n,vec3 w,vec3 wn){
  vec3 L=w-p; float d2=dot(L,L); L*=inversesqrt(d2);
  return vec3(max(dot(-L,wn),0.)*max(dot(n,L)*.75+.25,0.)/(1.+d2*9.));
}
void psxSceneVS(int vid,int iid){
  int s=vid+1;
  vec3 hi=floor(mtxTexel(s,0)*255.+.5), lo=floor(mtxTexel(s,1)*255.+.5);
  vec3 p=((hi*256.+lo)/65535.*2.-1.)*MTX_B;
  vec3 e=mtxTexel(s,2);
  vec3 n=octDecode(floor(e.xy*255.+.5)/255.);
  int mb=int(e.z*255.+.5), mat=mb&31, ax=(mb>>5)&3;
  vec3 alb=srgb2lin(mtxTexel(s,3));
  if(mat==21||mat==22){ float a=owlTurn(); vec3 q=p-OWLP; q.xz=rot(a)*q.xz; p=OWLP+q; n.xz=rot(a)*n.xz; }   // owl head
  if(mat==14&&p.y>.06&&length(p.xz-SNOWMAN.xz)<.22){ float hy=p.y-.06; p.y+=.05*HATBOB; p.x+=.12*HATBOB*hy; }   // snowman's hat bobs (and tips) on snare hits
  if(mat==19) alb=vec3(1.);   // cabin planks: colour from the tile
  // ---- lighting (per vertex) ----
  float MSm=GY.z, flk=mix(.9,flicker(),MP), FGl=fireGlow();
  float gainW=(.55+.75*FGl)*flk*mix(.06,1.,ST_WIN);   // house lights off without music: a faint ember only
  vec3 amb=vec3(.05,.07,.13)*(.6+.4*n.y);
  float wr=max(dot(n,MOON)*.6+.4,0.);
  vec3 key=vec3(.34,.45,.75)*wr*wr*.55*mix(1.,.5+.9*VOL,MP);   // moonlight: brighter when the music is loud
  vec3 warm=vec3(0.);
  if(length(p.xz)<5.){   // inside the globe: windows, lamp, tree lights
    warm+=winL(p,n,vec3(.25,-.12,-.56),vec3(0,0,-1))+winL(p,n,vec3(-.25,-.12,.56),vec3(0,0,1))+winL(p,n,vec3(.25,-.12,.56),vec3(0,0,1))
         +winL(p,n,vec3(.56,-.12,-.25),vec3(1,0,0))+winL(p,n,vec3(-.56,-.12,-.25),vec3(-1,0,0));
    warm*=vec3(1.,.58,.26)*2.4*gainW;
    vec3 L=LAMP-p; float d2=dot(L,L);
    warm+=vec3(1.,.7,.35)*.75*max(dot(n,L*inversesqrt(d2))*.7+.3,0.)/(1.+d2*4.)*ST_LANT*(1.+.9*THUMP)*lvl();   // lamp post (pulses on bass hits)
    vec3 Lt=TREE0-p; float dt=dot(Lt,Lt);
    vec3 TL=mix(WARMW,toneTint(drift3(vec3(1.,.72,.3),vec3(1.,.22,.18),vec3(.3,1.,.4))),MOOD);
    warm+=TL*.05*(.6+.5*MSm)/(1.+dt*3.)*ST_TREE*lvl();
  } else {               // outside: the candle on the sill, a little warm room fill
    vec3 L=CANDLE+vec3(0.,1.75,0.)-p; float d2=dot(L,L);
    warm+=vec3(1.,.6,.28)*2.2*max(dot(n,L*inversesqrt(d2)),0.)*flk*mix(.3,1.,MP)/(1.+d2*.25)+vec3(.09,.06,.04)*roomWake();   // candle burns low without music
    if(mat!=12&&p.y<-1.2) warm+=vec3(.3,.2,.13)*(.55+.45*n.y)*roomWake();   // warm room fill on the props on the table
  }
  vec3 add=vec3(0.);
  vec3 em=vec3(0.);
  int tile=-1; float ts=1.;
  if(mat==1||mat==10){ tile=0; ts=1.2; }                     // snow, ground snow
  else if(mat==2){ tile=1; ts=2.6; }                         // wood planks (bridge, fence, sled)
  else if(mat==19){ tile=7; ts=1.6; }                        // cabin: dark weathered plank colour tile
  else if(mat==3){ tile=2; ts=3.2; }                         // pine needles
  else if(mat==4){ tile=3; ts=2.2; }                         // stone
  else if(mat==12){ tile=5; ts=.16; }                        // table: wood_table colour tile (128 px)
  else if(mat==16){ tile=6; ts=.5; }                         // globe stand: rosewood colour tile (64 px)
  vec3 col=alb*(amb+key+warm);
  if(mat==5){ // window pane: the fire inside, stoked by the bass (the passing figure is drawn in the FS)
    float fg=FGl*(1.+.2*MP*sin(T*7.3+p.x*13.+p.z*9.));
    col=mix(vec3(.3,.06,.02)*.4,mix(vec3(1.,.42,.12),vec3(1.,.72,.38),clamp(fg-.4,0.,1.))*(.55+1.7*fg)*1.5*flk,ST_WIN);   // dark but for an ember
    tile=-4;
  } else if(mat==6){ col=mix(alb*(amb+key)*.5,vec3(1.,.8,.45)*2.6*(1.+.6*THUMP)*lvl(),ST_LANT); }   // lamppost glass (with the lanterns)
  else if(mat==15){ // the star on the tree: first on; shimmers (per vertex) and flares with the highs
    float sh=.5+.5*sin(T*(11.+7.*h11(p.x*91.+p.y*53.))+p.y*60.+p.x*37.);
    col=mix(alb*(amb+key)*.6,vec3(1.,.78,.32)*(1.1*lvl()+HIGHS*(.5+1.6*sh*sh)),ST_STAR);
  }
  else if(mat==7){ // lights: idle a steady dim glow; music: a strong pulse on every beat and a wave chasing round
                   // (faster with energy, GZ.x/GZ.w), switched on in a cascade as the music comes in
    float bp=beatPulse()*GZ.w, L=lvl();
    if(length(p.xz)<.9){ // string of lights along the cabin's eaves (Kenney red/green bulbs; warm white when calm)
      float ch=.5+.5*sin(GZ.x*TAU-p.z*7.-sign(p.x)*1.6);
      float on=lightOn(ST_ROOF,fract((p.z+.62)*.8+(p.x>0.?.5:0.)));
      col=mix(alb*(amb+key)*.35,mix(WARMW,toneTint(alb/max(max(alb.r,alb.g),.05)),MOOD)*bulbI(bp,ch,p.z*3.)*1.5*L,on);
    } else {             // the decorated tree: a wave of light chasing up and round
      vec3 q=p-TREE0; vec3 h=h33(floor(p*14.));
      vec3 TL=drift3(vec3(1.,.72,.3),vec3(1.,.22,.18),vec3(.3,1.,.4));
      vec3 lw=h.x<.25?vec3(1.,.15,.08):h.x<.5?vec3(1.,.45,.1):h.x<.75?vec3(1.,.8,.25):vec3(.25,1.,.3);   // warm set: red, amber, gold, green
      vec3 lk=h.x<.25?vec3(.25,.45,1.):h.x<.5?vec3(.9,.95,1.):h.x<.75?vec3(.3,.9,1.):vec3(.25,1.,.4);    // crisp set: blue, white, cyan, green
      vec3 lc=mix(WARMW,mix(TL,mix(lw,lk,TONE),.75),MOOD);                                             // calm: one soft tone
      float ch=.5+.5*sin(GZ.x*TAU-q.y*5.-atan(q.z,q.x));
      col=mix(alb*(amb+key)*.35,lc*bulbI(bp,ch,q.y*4.)*1.5*L,lightOn(ST_TREE,clamp((p.y-TREE0.y)/1.4,0.,1.)));   // bottom to top
    }
  }
  else if(mat==20){ // path lantern glass: lit one per bar
    int li=0; float bd=9.;
    for(int i=0;i<8;i++){ float d=length(p.xz-LANT[i].xz); if(d<bd){ bd=d; li=i; } }
    float l=lanternLit(li);
    col=mix(alb*(amb+key)*.6,vec3(1.,.68,.3)*2.6,l);
  }
  else if(mat==22){ col=mix(vec3(.2,.13,.08)*(amb+key)*2.,alb*(amb+key+warm)+vec3(1.,.72,.2)*.35,smoothstep(.3,.7,MP)*step(abs(OWL),.55)); }   // owl eyes: shut while it sleeps, blink on hi-hats
  else if(mat==8){ col+=alb*(.12+.6*HIGHS*step(.7,h31(floor(p*16.)))); }   // ornaments glint with the highs
  else if(mat==9){ // frozen pond: dark ice, the room and the windows mirrored per vertex
    vec3 v=normalize(p-CA.xyz); vec3 rr=reflect(v,vec3(0,1,0));
    col=vec3(.02,.04,.08)+alb*key*.6+roomCol(rr)*.35+warm*.5;
  } else if(mat==11){ // brass rings: candle and room glints
    vec3 v=normalize(p-CA.xyz); vec3 rr=reflect(v,n);
    col=alb*(amb+key*.5+warm*.8)+roomCol(rr)*alb*1.2+vec3(1.,.7,.35)*pow(max(dot(rr,normalize(CANDLE+vec3(0.,1.75,0.)-p)),0.),12.)*.8;
  } else if(mat==13){ col=alb*(.08+warm*.6)+vec3(1.,.55,.2)*.25*smoothstep(-1.9,-1.4,p.y); }   // wax, lit from the flame above
  else if(mat==12){ // table: fades into the dark room with distance
    float fd=smoothstep(9.,20.,length(p.xz));
    col*=.9*(1.-fd); add=roomCol(normalize(p-CA.xyz))*.8*fd;
  }
  else if(mat==16||mat==17){ // lacquered stand, glazed mug and plate: room reflection and a candle glint
    vec3 v=normalize(p-CA.xyz); vec3 rr=reflect(v,n); float fr=.04+.5*pow(1.-abs(dot(v,n)),4.);
    add=roomCol(rr)*fr*.6+vec3(1.,.7,.35)*pow(max(dot(rr,normalize(CANDLE+vec3(0.,1.75,0.)-p)),0.),16.)*.5;
  }
  else if(mat==18){ col=alb*(amb+key*.5+warm)+vec3(.03,.012,.005); }   // cocoa
  if(mat==19&&length(p.xz)<.9) col+=alb*vec3(1.,.6,.3)*.22*gainW;   // cabin planks: warm glow spilling from the windows
  if(ST_WREATH>0.&&mat!=19&&mat!=5){ // door wreath: little lights in its needles (busier music), in the mood colours
    vec3 dw=p-WREATH;
    if(dot(dw,dw)<.0144){ float hw=h31(floor(p*90.)); vec3 wc=hw<.33?vec3(1.,.2,.12):hw<.66?vec3(1.,.75,.2):vec3(.25,1.,.35);
      col+=mix(WARMW,toneTint(wc),MOOD)*(.25+.9*step(.55,hw)*(.6+.4*sin(T*3.+hw*40.)))*ST_WREATH*lvl(); }
  }
  if(mat==1||mat==10){ // snow: slightly brighter, bluish shadows
    col=alb*(amb*1.3+key*1.15+warm)+vec3(.0,.005,.02);
  }
  vec3 nt=nightTint(); vC=col*nt; vAdd=add*nt;
  vTile=tile; vP=p; vFx=(mat==10&&length(p.xz)<3.3)?1:0;
  vec4 c=projectPSX(p);
  vec2 uv=(ax==0?p.zy:ax==1?p.xz:p.xy)*ts;
  vUVw=vec3(uv*c.w,c.w);
  gl_Position=c;
}
// ---- snow: instanced square sprites; instance 0 = the candle flame, 1..8 = chimney smoke puffs, 9 = shooting star (10..12 spare),
//      13..18 = cocoa steam, 19..26 = path lantern halos, 27.. = flakes ----
out vec2 vQ;
void psxSnowVS(int vid,int iid){
  vec2 cq=vec2(vid&1,vid>>1)*2.-1.;
  vQ=cq; vTile=-1; vUVw=vec3(0.,0.,1.); vAdd=vec3(0.); vP=vec3(0.); vFx=0;
  if(iid==0){ // candle flame (soft additive billboard, flickering)
    vec3 fp=CANDLE+vec3(.02*sin(T*5.),1.74,0.);
    vec4 c=projectPSX(fp);
    float fl=(.95+MP*(.05+.1*sin(T*9.)+.08*(tnoise(vec2(T*4.,7.))-.5))+.03*sin(T*2.))*(1.+.25*GZ.z);   // steady when idle, livelier and taller with the music
    vec2 sz=vec2(.09,.2)*fl*camFoc()*2.*vec2(R.y/R.x,1.);
    c.xy+=cq*sz+vec2(0.,.35*sz.y);
    fl*=mix(.6,1.,MP);   // burns low without music
    vC=vec3(1.,.6,.25)*1.6*fl; vTile=-2;
    gl_Position=c; return;
  }
  if(iid>=13&&iid<=18){ // steam over the cocoa: slow stippled wisps
    float k=float(iid-13), age=fract(T*.18+k/6.)*5.5;
    vec3 sp=MUG+vec3(.25*sin(age*1.3+k*2.)+.1*age,age*.55,.2*cos(age*1.1+k));
    vec4 c=projectPSX(sp);
    float sz=(.25+.16*age)*camFoc()*2.;
    c.xy+=cq*sz*vec2(R.y/R.x,1.);
    vC=vec3(.6,.6,.62)*smoothstep(0.,.6,age)*smoothstep(5.5,2.,age)*.55; vTile=-3;
    gl_Position=c; return;
  }
  if(iid==9){ // shooting star on big moments (XS.x age): one streak high in the globe, ~1.2 s
    float age=XS.x;
    if(age>1.3){ gl_Position=vec4(0.,0.,2.,1.); return; }
    // across the far side of the globe as seen from the camera (direction from XS.y), high and slightly falling
    float a0=atan(-CA.z,-CA.x)-.8+(XS.y-.5)*1.4, u=clamp(age/1.1,0.,1.);
    vec3 A0=vec3(3.7*cos(a0),1.5,3.7*sin(a0)), A1=vec3(3.5*cos(a0+1.6),.85,3.5*sin(a0+1.6));
    vec3 hd=mix(A0,A1,u), tl=hd-normalize(A1-A0)*1.3*min(u*3.,1.);
    vec4 c0=projectPSX(tl,false), c1=projectPSX(hd,false);
    if(c0.w<.05||c1.w<.05){ gl_Position=vec4(0.,0.,2.,1.); return; }
    vec2 n0=c0.xy/c0.w, n1=c1.xy/c1.w, d=n1-n0; d.x*=R.x/R.y;
    vec2 pr=normalize(vec2(-d.y,d.x)+1e-5); pr.x*=R.y/R.x;
    vec2 q=mix(n0,n1,cq.x*.5+.5)+pr*cq.y*3.5/R.y;
    vQ=cq; vTile=-6;
    vC=vec3(.9,.95,1.)*2.6*smoothstep(0.,.08,age)*(1.-smoothstep(.85,1.25,age));
    gl_Position=vec4(q,c1.z/c1.w,1.); return;
  }
  if(iid<=12){ // smoke: one puff per kick (ChristmasLogic: ages XPA/XPB, strengths from the bass XSA/XSB), rising,
               // curling and growing; a strong bass makes it bigger and thicker
    int k=min(iid-1,7); float age=k<4?XPA[k]:XPB[k-4], st=k<4?XSA[k]:XSB[k-4];
    if(iid>8||age>4.6||st<=0.){ gl_Position=vec4(0.,0.,2.,1.); return; }
    float hgt=.62*age/(1.+.3*age)*(.6+.6*VOL);           // shoots up, then drifts (puffs stay apart); taller when loud
    float cu=hgt*2.1-T*.55+.8*sin(hgt*1.2-T*.27)+float(k)*.7;
    vec3 sp=CHIM+vec3(vec2(sin(cu),cos(cu*.9))*(.04+.09*hgt)+vec2(.14,.03)*hgt,0.).xzy+vec3(0.,hgt+.03,0.);
    vec4 c=projectPSX(sp);
    float sz=(.06+.14*hgt)*(.7+.7*st)*(1.+.45*exp(-age*5.))*(.6+.6*VOL)*camFoc()*2.;   // pops out of the chimney
    c.xy+=cq*sz*vec2(R.y/R.x,1.);
    float den=(.6+1.*st)*(.25+VOL)*smoothstep(0.,.1,age)*smoothstep(4.6,2.,age);   // thin wisps when quiet
    vC=vec3(.6,.62,.7)*den; vTile=-3;
    gl_Position=c; return;
  }
  if(iid<=26){ // path lantern halos (soft additive glow, lit with the lanterns)
    int i=iid-19; float l=lanternLit(i);
    vec3 lp=LANT[i]; lp+=normalize(CA.xyz-lp)*.08;   // in front of the glass
    vec4 c=projectPSX(lp,false);
    c.xy+=cq*.15*camFoc()*2.*vec2(R.y/R.x,1.);
    vC=vec3(1.,.6,.26)*.5*l; vTile=-5;
    if(l<=.01) c=vec4(0.,0.,2.,1.);
    gl_Position=c; return;
  }
  // snow flakes (instances 27..): square, 1-2.5 px, positioned with sub-pixel coverage so slow falling stays smooth
  vec4 h=vec4(h33(vec3(float(iid),1.7,3.1)),h11(float(iid)*.731+.17));
  float A=clamp(GX.x,0.,1.2);
  float air=mix(.03,.05+.88*A,MP);                         // share of flakes aloft: a few without music .. a blizzard
  float vis=smoothstep(air,air-.12,h.x);
  float r=4.6*sqrt(h.z), a=h.w*TAU;
  float H=5.4;
  float y=-1.25+mod(h.y*H-GX.z*2.2-.1*THUMP*(.6+.4*h.x),H);   // fall; strong kicks push it down for a moment
  vec3 p=vec3(r*cos(a),y,r*sin(a));
  float sw=GX.y*(1.1-.12*r);                               // swirl around the axis
  p.xz=rot(sw)*p.xz;
  p.x+=.06*sin(T*.4+h.x*20.); p.z+=.06*cos(T*.35+h.y*17.);
  float rr=length(p); vis*=smoothstep(GR-.05,GR-.3,rr);   // stay inside the glass
  vec4 c=projectPSX(p,false);
  float hs=clamp((.012+.008*h.y)*mix(1.8,.9,clamp(A,0.,1.))*camFoc()*R.y/max(c.w,.1),.5,1.9);   // half-size in internal pixels: big lazy flakes when calm
  c.xy+=cq*(hs+1.)/R*2.*c.w;          // quad one pixel larger; the FS weights each pixel by its coverage
  vQ=cq*(hs+1.); vUVw=vec3(hs,0.,1.);
  float fade=mix(1.,.5,clamp(c.w/10.,0.,1.));
  vC=vec3(.95,.98,1.)*vis*fade*(.9+.4*h.y)*mix(vec3(.7,.75,.9),vec3(1.),WARMTH);
  float sk=fract(h.x*7.31+h.z*3.17);                       // sparkling flakes: a share (up to ~45%) twinkles with the highs
  if(sk<.45*HIGHS){ float tw=.5+.5*sin(T*(8.+9.*sk)+h.y*41.); vC*=1.+2.4*HIGHS*tw*tw*tw*tw; }
  if(vis<=.001) c=vec4(0.,0.,2.,1.);                       // culled
  gl_Position=c;
}
// ---- the glass: low-poly sphere (32 x 18), additive ----
void psxGlassVS(int vid,int iid){
  const int SEG=32, RING=18;
  int q=vid/6, k=vid-q*6; int i=q%SEG, j=q/SEG;
  int di=(k==1||k==2||k==4)?1:0, dj=(k==2||k==4||k==5)?1:0;
  float th=float(j+dj)/float(RING)*1.83, ph=float(i+di)/float(SEG)*TAU;
  vec3 n=vec3(sin(th)*cos(ph),cos(th),sin(th)*sin(ph));
  vec3 p=n*GR;
  vec3 v=normalize(p-CA.xyz);
  float inside=length(CA.xyz)<GR?1.:0.;
  float cosi=abs(dot(v,n));
  float fres=pow(1.-cosi,3.);
  vec3 rr=reflect(v,n);
  vec3 col=vec3(.25,.36,.6)*fres*.35+roomCol(rr)*(.05+1.1*fres)*(1.-.5*inside);
  // frost grows up from the base with the bass
  float fr=GX.w*.9-(n.y+.75)*.75+(tnoise3(n*3.5+5.)-.5)*.7+.1;
  col+=vec3(.5,.62,.85)*.22*smoothstep(0.,.25,fr);
  // window glint (a soft Gouraud highlight from the room's window) and a candle glint
  col+=vec3(.7,.8,1.)*pow(max(dot(rr,normalize(vec3(-.6,.5,-.62))),0.),24.)*.6*roomWake();
  col+=vec3(1.,.65,.3)*pow(max(dot(rr,normalize(CANDLE+vec3(0.,1.75,0.)-p)),0.),40.)*.5*(1.-inside);
  col+=vec3(.5,.6,.85)*.04*GY.z*pow(.5+.5*sin(dot(n,vec3(3.,5.,2.))*2.-T*.4),6.);   // mids shimmer
  { // frost glints along the rim with the highs: random grid vertices near the silhouette blink (hash, no loops)
    vec2 gv=vec2(float(i+di),float(j+dj)); float gk=floor(T*6.+h21(gv)*6.);
    col+=vec3(.8,.9,1.)*1.4*HIGHS*step(.93,h21(gv+gk*7.13))*smoothstep(.5,.85,1.-cosi);
  }
  col*=smoothstep(-1.3,-1.,p.y)*.7+.3;
  vC=col*nightTint(); vTile=-1; vUVw=vec3(0.,0.,1.); vAdd=vec3(0.); vP=vec3(0.); vFx=0;
  gl_Position=projectPSX(p);
}
#endif

#ifdef GEOM_FS
// ---------------- fragment stage ----------------
in vec3 vC;
in vec3 vAdd;
in vec3 vUVw;
flat in int vTile;
in vec3 vP;
flat in int vFx;
// window light patches on the snow: the fire light (WLIGHT) through each window's opening, with the cross bars and
// the passing figure's shadow
float windowPatches(vec3 g){
  vec2 fig=figure(); float s=0.;
  for(int i=0;i<5;i++){
    vec2 n=WINN[i]; float dw=dot(WINC[i].xz,n), dg=dot(g.xz,n);
    if(dg<dw+.01) continue;
    vec3 x=mix(g,WLIGHT,(dg-dw)/dg);                             // WLIGHT.xz = 0
    vec2 m=vec2(dot(x.xz-WINC[i].xz,vec2(-n.y,n.x)),x.y-WINC[i].y);
    vec2 e=abs(m)-vec2(.1,.125);
    float w=smoothstep(.01,-.004,max(e.x,e.y));
    w*=smoothstep(.006,.012,abs(m.x))*smoothstep(.006,.012,abs(m.y-.01));   // cross bars
    if(float(i)==fig.x) w*=1.-.9*figOcc(m,fig.y);
    s+=w/(1.+(dg-dw)*5.);
  }
  return s;
}
float pathD(vec2 p){
  float d=9.;
  for(int i=0;i<6;i++){ vec2 a=PATHP[i], b=PATHP[i+1]-a, pa=p-a; d=min(d,length(pa-b*clamp(dot(pa,b)/dot(b,b),0.,1.))); }
  return d;
}
vec4 psxSceneFS(){
  vec3 c=vC;
  vec2 uv=vUVw.xy/vUVw.z;                                    // affine: interpolated in screen space
  if(vTile==5){ ivec2 t=ivec2(floor(uv*128.))&127; c*=srgb2lin(texelFetch(T1,ivec2(320+t.x,t.y),0).rgb)*2.2; }   // table
  else if(vTile==6){ ivec2 t=ivec2(floor(uv*64.))&63; c*=srgb2lin(texelFetch(T1,ivec2(t.x,64+t.y),0).rgb)*5.; }   // stand (dark rosewood)
  else if(vTile==7){ ivec2 t=ivec2(floor(uv*64.))&63; c*=srgb2lin(texelFetch(T1,ivec2(64+t.x,64+t.y),0).rgb)*2.1; }   // cabin (weathered planks)
  else if(vTile==-4){ // window pane: someone walks past inside now and then
    int wi=abs(vP.z)>abs(vP.x)?(vP.z<0.?0:(vP.x<0.?1:2)):(vP.x>0.?3:4);
    vec2 n=WINN[wi], fig=figure();
    if(float(wi)==fig.x) c=mix(c,c*.1+vec3(.015,.008,.004),figOcc(vec2(dot(vP.xz-WINC[wi].xz,vec2(-n.y,n.x)),vP.y-WINC[wi].y),fig.y));
  }
  else if(vTile>=0){
    ivec2 t=ivec2(floor(uv*64.))&63;
    c*=texelFetch(T1,ivec2(vTile*64+t.x,t.y),0).r*2.;        // nearest 64x64 tile, 16 greys, neutral 0.5
  }
  if(vFx==1){ // ground near the cabin: trodden path, lantern light pools, window light patches
    float pd=pathD(vP.xz)+.02*(tnoise(vP.xz*40.)-.5);
    c*=mix(vec3(.6,.64,.78),vec3(1.),smoothstep(.06,.12,pd));
    vec3 lp=vec3(0.);
    for(int i=0;i<8;i++){ vec3 d=vP-LANT[i]; lp+=lanternLit(i)*exp(-dot(d,d)*42.); }
    c+=vec3(1.,.5,.18)*lp*.7+vec3(1.,.55,.22)*windowPatches(vP)*(.25+.75*fireGlow())*.6*ST_WIN;
  }
  return vec4(c+vAdd,1.);
}
in vec2 vQ;
vec4 psxSnowFS(){
  if(vTile==-2){ // flame: teardrop with a hot core, chunky at the low resolution
    vec2 q=vQ; float d=length(vec2(q.x*(1.3+.7*q.y),q.y*.8+.1));
    float f=smoothstep(1.,.3,d), core=smoothstep(.5,.1,length(q-vec2(0.,-.35)));
    return vec4(vC*(f*.8+core*.9)+vec3(.0,.0,.15)*smoothstep(.0,-.8,q.y)*f,1.);
  }
  if(vTile==-3){ // smoke: PS1-style screen-door transparency (4x4 ordered threshold), soft round puff
    float a=smoothstep(1.,.2,length(vQ))*clamp(length(vC)*1.6,0.,1.);
    ivec2 d=ivec2(gl_FragCoord.xy)&3; int k=d.x+d.y*4;
    float th=(float(k==0?0:k==1?8:k==2?2:k==3?10:k==4?12:k==5?4:k==6?14:k==7?6:k==8?3:k==9?11:k==10?1:k==11?9:k==12?15:k==13?7:k==14?13:5)+.5)/16.;
    if(a<th) discard;
    return vec4(vec3(.16,.17,.2)+vC*.15,1.);
  }
  if(vTile==-5){ float r=max(1.-length(vQ),0.); return vec4(vC*r*r,1.); }   // lantern halo
  if(vTile==-6){ float a=vQ.x*.5+.5; return vec4(vC*a*a*a*max(1.-abs(vQ.y),0.),1.); }   // shooting star: bright head, fading tail
  float hs=vUVw.x;                                           // snow flake: box coverage of this pixel
  vec2 cov=clamp(hs+.5-abs(vQ),0.,1.);
  return vec4(vC*cov.x*cov.y,1.);
}
vec4 psxGlassFS(){ return vec4(vC,1.); }
#endif

#ifndef VERT
// ---------------- once layer RM: graded low-res room (old room() without the per-frame parts) ----------------
float bokehD(vec2 q,float r){ float l=length(q); return smoothstep(r,r*.82,l)*(.7+.3*smoothstep(r*.4,r,l)); }
float angd(float a,float b){ return mod(a-b+PI,TAU)-PI; }
// the room's window (where the photo has one): azimuth WAZ, elevation -.12...26 (half-size .2 x .19)
#define WAZ 3.5
vec2 winQ(float az,float e){ return vec2(angd(az,WAZ),e-.07); }
float winBox(vec2 q){ vec2 d=abs(q)-vec2(.2,.19); return max(d.x,d.y); }
vec3 envTap(vec2 uv,float lod){ return pow(textureLod(T2,uv,lod).rgb,vec3(2.2)); }
vec4 roomBake(vec2 fc){
  float az=(fc.x/R.x-.5)*TAU, e=(fc.y/R.y)*2.-1.;
  vec2 uv=vec2(az/TAU+.5+.18,.5-asin(e)/PI);
  vec2 o=vec2(.012,.02);
  vec3 c=envTap(uv,3.)*.5+(envTap(uv+o*.6,3.4)+envTap(uv-o*.6,3.4))*.25;
  float lum=dot(c,vec3(.3,.5,.2));
  c=mix(vec3(lum),c,1.15)*vec3(.62,.44,.3);
  c=min(c,vec3(.5,.34,.2));
  c*=.45*mix(1.,.25,smoothstep(.05,.5,e));
  { // window: blurred night outside (dark sky, snowy ground glow, tree tops), dark wooden frame and cross bars
    vec2 q=winQ(az,e); float wb=winBox(q);
    if(wb<.04){
      vec3 nt=mix(vec3(.1,.12,.17),vec3(.02,.03,.065),smoothstep(-.17,.08,q.y));
      float tr=smoothstep(.015,-.015,q.y+.07-.05*abs(sin(q.x*26.+1.))-.025*sin(q.x*63.));
      nt=mix(nt,vec3(.015,.025,.04),tr*.75);
      float bars=max(smoothstep(.014,.005,abs(q.x)),smoothstep(.014,.005,abs(q.y-.02)));
      nt=mix(nt,vec3(.035,.02,.012),max(bars,smoothstep(-.03,-.012,wb))*.9);
      c=mix(c,nt*.85,smoothstep(.03,-.005,wb));
    }
  }
  float m=0.;
  for(int j=0;j<4;j++){   // candles at different distances: big soft bokeh discs
    float fj=float(j);
    vec2 cp=vec2(-.2+fj*1.7+.3*sin(fj*2.3),-.06+.05*sin(fj*1.7));
    float r=.05+.035*h11(fj+.3);
    vec2 q=vec2(angd(az,cp.x),e-cp.y);
    float b=bokehD(q,r)*.5+exp(-dot(q,q)/(r*r*9.))*.1;
    c+=vec3(1.,.58,.24)*b; m=max(m,b);
  }
  float ms=0.;
  { float sy=.42-.04*cos(az*3.)-.03*sin(fract(az*1.5)*PI);
    float sx=az*9.; float si=floor(sx); float sc=fract(sx)-.5;
    vec2 q=vec2(sc/9.,e-sy); float hb=h11(si*7.3);
    vec3 lc=hb<.6?vec3(1.,.62,.28):hb<.8?vec3(1.,.3,.2):vec3(.5,.8,.4);
    float b=bokehD(q,.022); c+=lc*b*.45; ms=b; }
  // a: light mask for the live flicker (< .5 candle amount, >= .5 string light + phase)
  float a=ms>.05?.5+.49*fract(h11(floor(az*9.)*7.3)*7.):clamp(m*.9,0.,.49);
  return vec4(min(c*.5,vec3(1.)),a);
}
// ---------------- full-screen pass: the room behind everything (nearest, low res) ----------------
vec3 render(vec2 p){
  vec3 ro=CA.xyz;
  vec3 rd=camMat(ro,CB.xyz,0.)*normalize(vec3(p,camFoc()));
  vec4 r=roomTexel(rd);
  vec3 c=r.rgb*2.;
  if(r.a>=.5){ // string lights: pulse on the beat, a wave chasing along the string (faster with energy)
    float ph=(r.a-.5)*2.*20., ch=.5+.5*sin(GZ.x*TAU-atan(rd.z,rd.x)*4.+ph*.3);
    c*=mix(mix(.18,.5,MP),(.35+1.5*beatPulse()*GZ.w+.8*smoothstep(.5,.95,ch)*GZ.w+.35*(1.-GZ.w)*(.5+.5*sin(T*1.1+ph)))*lvl(),lightOn(ST_ROOF,fract(ph*.37)));
  }
  else if(r.a>.02){ c*=mix(1.-r.a*1.6,1.+r.a*(2.4*GZ.z-.3+.9*(tnoise(vec2(T*(2.+5.*GZ.z),r.a*40.))-.5)),MP); }   // candles: burn low without music, brighter and livelier with it
  c*=nightTint()*roomWake()*mix(1.,.7+.5*VOL,MP);   // asleep without music; brighter when the music is loud
  { // snow falling behind the room's window (two blurred layers)
    vec2 q=winQ(atan(rd.z,rd.x),rd.y);
    if(winBox(q)<-.012){
      float sn=0.;
      for(int l=0;l<2;l++){
        float fl=float(l), cs=.028+.02*fl;
        vec2 u=vec2(q.x+.012*sin(T*.4+fl*2.+q.y*9.),q.y+T*(.022+.018*fl))/cs, h=h22(floor(u)+fl*17.);
        float r=.12+.08*fl;
        sn+=smoothstep(r,r*.15,length(fract(u)-.2-.6*h))*step(.3,h.x)*(.6+.4*fl);
      }
      c+=vec3(.5,.55,.65)*sn*.22*smoothstep(-.012,-.03,winBox(q));
    }
  }
  return c;
}
#endif
