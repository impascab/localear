
uniform float BLOOM, EXPO;
uniform vec2 SC;          // composite scale (render scale) -> uv range of the composite texture
void main(){
  vec2 uv0=gl_FragCoord.xy/R, uv=uv0*SC;
  vec3 c=textureLod(P,uv,0.).rgb;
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
  c*=1.-.35*dot(q,q)*1.6;
  c+= (h21(gl_FragCoord.xy+fract(T)*91.)-.5)/255.;
  o=vec4(clamp(c,0.,1.),1.);
}