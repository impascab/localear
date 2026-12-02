
uniform float BLOOM, EXPO;
uniform vec2 SC;          // composite scale (render scale) -> uv range of the composite texture
void main(){
  vec2 uv0=gl_FragCoord.xy/R, uv=uv0*SC;
  vec2 cp=floor(uv*R);                       // composite pixel under this output pixel (nearest)
  vec3 c=textureLod(P,(cp+.5)/R,0.).rgb;
  vec3 b=vec3(0.);
  float wsum=0.;
  for(int l=1;l<=7;l++){
    float lod=float(l);
    vec2 px=exp2(lod)/R;
    vec3 s=textureLod(P,uv,lod).rgb*.4
      +(textureLod(P,uv+vec2(px.x,px.y)*.7,lod).rgb+textureLod(P,uv+vec2(-px.x,px.y)*.7,lod).rgb
      +textureLod(P,uv+vec2(px.x,-px.y)*.7,lod).rgb+textureLod(P,uv+vec2(-px.x,-px.y)*.7,lod).rgb)*.15;
    float w=1.0/(1.0+abs(lod-3.5));
    b+=s*w; wsum+=w;
  }
  b/=wsum;
  c+=BLOOM*b*0.9;
  c*=EXPO;
  c=c*(2.51*c+.03)/(c*(2.43*c+.59)+.14);
  vec2 q=uv0-.5;
  c*=1.-.3*dot(q,q)*1.6;
  ivec2 d=ivec2(cp)&3;
  int k=d.x+d.y*4;
  float dm=float(k==0?-4:k==1?0:k==2?-3:k==3?1:k==4?2:k==5?-2:k==6?3:k==7?-1:k==8?-3:k==9?1:k==10?-4:k==11?0:k==12?3:k==13?-1:k==14?2:-2);
  c=floor(clamp(clamp(c,0.,1.)*255.+dm,0.,255.)/8.)/31.;   // 8-bit + dither offset, truncated to 5 bits
  o=vec4(c,1.);
}