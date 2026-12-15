// ORBIT / SHIOSAI. Стеклянный граммофон: трассировка лучей по полю расстояний (SDF) в WebGL.
// Материал — прозрачное стекло с радужной плёнкой, как у стеклянного цветка: френелевские
// блики студийных софтбоксов, дисперсия на рёбрах, сквозь стекло виден ночной залив.
// Пластинка — полупрозрачный тёмный металл с бороздками и анизотропным бликом.
// Сценарий прокрутки p ∈ [0;1]: покой → приближение к пластинке → поворот на вид сверху →
// нырок в центральное отверстие, из которого раскрывается зал.
function glassGramophone(canvas, backdrop) {
  const gl = canvas.getContext('webgl', {alpha: false, antialias: false, premultipliedAlpha: false, preserveDrawingBuffer: true});
  if (!gl) return null;
  const {sin, cos, PI, min, max, hypot, atan2, asin, exp} = Math;
  const clamp = x => min(1, max(0, x));
  const ease = (a, b, x) => { const u = clamp((x - a) / (b - a)); return u * u * (3 - 2 * u); };
  const mix = (a, b, t) => a + (b - a) * t;

  const VS = 'attribute vec2 p;varying vec2 v;void main(){v=p;gl_Position=vec4(p,0.,1.);}';
  const FS = `precision highp float;
varying vec2 v;
uniform vec2 res;
uniform vec3 ro, fw, rt, up;
uniform float fov, spin, time, glow, shift, bgZoom, armLift, quality, bgMix;
uniform sampler2D bay, label;
uniform vec2 bayAspect;

const float PI=3.14159265;
// Раструб: ось, длина. Горло соединено с корпусом изогнутой трубкой.
const vec3 HO=vec3(-.70,.78,-.40);
const vec3 HD=vec3(-.1374,.5774,.8049);
const float HL=1.02;

float sdRoundBox(vec3 p, vec3 b, float r){vec3 q=abs(p)-b+r;return length(max(q,0.))+min(max(q.x,max(q.y,q.z)),0.)-r;}
float sdCyl(vec3 p, float r, float h){vec2 d=abs(vec2(length(p.xz),p.y))-vec2(r,h);return min(max(d.x,d.y),0.)+length(max(d,0.));}
float sdCapsule(vec3 p, vec3 a, vec3 b, float r){vec3 pa=p-a,ba=b-a;float h=clamp(dot(pa,ba)/dot(ba,ba),0.,1.);return length(pa-ba*h)-r;}
float sdTorus(vec3 p, vec2 t){vec2 q=vec2(length(p.xz)-t.x,p.y);return length(q)-t.y;}
float smin(float a,float b,float k){float h=clamp(.5+.5*(b-a)/k,0.,1.);return mix(b,a,h)-k*h*(1.-h);}
mat2 rot(float a){float c=cos(a),s=sin(a);return mat2(c,-s,s,c);}

// Классический раструб: экспоненциальное раскрытие из восьми спаянных панелей,
// по швам — тонкие рёбра, по краю — завальцовка.
float hornR(float s){
  float u=clamp(s/HL,0.,1.);
  return .045+.012*u+.43*(exp(3.2*u)-1.)/(exp(3.2)-1.);
}
float hornShell(vec3 p){
  vec3 q=p-HO;float s=dot(q,HD);
  vec3 X=normalize(cross(HD,vec3(0.,1.,0.)));vec3 Y=cross(X,HD);
  vec2 w=vec2(dot(q,X),dot(q,Y));
  float rho=length(w),th=atan(w.y,w.x);
  float u=clamp(s/HL,0.,1.);
  float r=hornR(s);
  float seam=pow(abs(cos(4.*th)),40.)*.006*smoothstep(.05,.4,u);
  float dr=.47*3.2*exp(3.2*u)/(exp(3.2)-1.)+.012;
  float d=(abs(rho-r-seam)-.006)/sqrt(1.+dr*dr);
  d=max(d,max(s-HL,-s));
  // завальцованный край
  vec2 lip=vec2(s-HL,rho-hornR(HL));
  d=min(d,length(lip)-.016);
  return d;
}

// Сцена из одного материала. id: 1 — корпус, 2 — пластинка, 3 — этикетка, 4 — раструб, 5 — тонарм
vec2 map(vec3 p){
  // корпус: короб со скошенными рёбрами, профильная крышка и цоколь
  float body=sdRoundBox(p-vec3(0.,.17,0.),vec3(.60,.13,.56),.035);
  body=min(body,sdRoundBox(p-vec3(0.,.305,0.),vec3(.64,.012,.60),.012));
  body=min(body,sdRoundBox(p-vec3(0.,.035,0.),vec3(.64,.025,.60),.02));
  // ножки-шары
  vec3 f=vec3(abs(p.x)-.55,p.y+.005,abs(p.z)-.51);
  body=min(body,length(f)-.04);
  vec2 res=vec2(body,1.);
  float plat=sdCyl(p-vec3(0.,.333,0.),.50,.013);
  if(plat<res.x)res=vec2(plat,1.);
  vec3 q=p-vec3(0.,.354,0.);
  float rec=sdCyl(q,.47,.005);
  rec=max(rec,-(length(q.xz)-.016));
  if(rec<res.x)res=vec2(rec,length(q.xz)<.155?3.:2.);
  // трубка-«гусиная шея» от корпуса к горлу раструба: дуга из трёх отрезков
  vec3 a0=vec3(-.50,.30,-.42),a1=vec3(-.60,.50,-.47),a2=vec3(-.68,.68,-.45),a3=HO+HD*.03;
  float neck=sdCapsule(p,a0,a1,.035);
  neck=smin(neck,sdCapsule(p,a1,a2,.036),.07);
  neck=smin(neck,sdCapsule(p,a2,a3,.040),.07);
  float horn=smin(hornShell(p),neck,.03);
  // латунное кольцо горла — той же формы, того же материала
  if(horn<res.x)res=vec2(horn,4.);
  // тонарм: стойка с кольцом, изогнутый рычаг, головка с иглой
  vec3 pv=vec3(.47,.31,-.40);
  float arm=sdCyl(p-pv-vec3(0.,.055,0.),.04,.055);
  arm=min(arm,sdTorus(p-pv-vec3(0.,.11,0.),vec2(.04,.008)));
  vec3 head=vec3(.18,.38+armLift,.16);
  vec3 bend=vec3(.30,.43+armLift*.5,.02);
  arm=min(arm,sdCapsule(p,pv+vec3(0.,.125,0.),bend,.012));
  arm=min(arm,sdCapsule(p,bend,head+vec3(.02,.012,-.03),.012));
  arm=min(arm,sdRoundBox(p-head,vec3(.04,.011,.026),.008));
  if(arm<res.x)res=vec2(arm,5.);
  return res;
}
vec3 normal(vec3 p){
  vec2 e=vec2(.0006,0.);
  return normalize(vec3(map(p+e.xyy).x-map(p-e.xyy).x,map(p+e.yxy).x-map(p-e.yxy).x,map(p+e.yyx).x-map(p-e.yyx).x));
}
// затенение в углах и стыках делает форму объёмной
float occlusion(vec3 p, vec3 n){
  float o=0.,w=1.;
  for(int i=1;i<=5;i++){float h=.018*float(i);o+=w*(h-map(p+n*h).x);w*=.62;}
  return clamp(1.-o*5.,0.,1.);
}

// Студия: мягкий серо-синий фон и чёткие софтбоксы — их отражения рисуют форму металла
vec3 env(vec3 d){
  vec3 c=mix(vec3(.06,.07,.11),vec3(.20,.23,.34),clamp(d.y*.7+.3,0.,1.));
  c+=vec3(.10,.11,.15)*smoothstep(.2,-.3,d.y);
  float s1=smoothstep(.14,.06,abs(d.x+.32))*smoothstep(.05,.45,d.y)*smoothstep(-.95,-.3,d.z);
  float s2=smoothstep(.08,.03,abs(d.y-.12+.25*d.x))*smoothstep(.15,.6,d.x);
  float s3=smoothstep(.07,.02,abs(d.z-.58))*smoothstep(-.1,.5,d.y)*smoothstep(.1,-.45,d.x);
  float top=smoothstep(.80,.93,d.y)*smoothstep(.30,.18,abs(d.x+.1*d.z));
  c+=vec3(1.)*s1*2.6+vec3(.92,.95,1.)*s2*2.2+vec3(.95,.93,1.)*s3*1.9+vec3(.95,.96,1.)*top*.65;
  c+=vec3(.35,.70,1.)*smoothstep(.07,0.,abs(d.y+.02))*.5;
  return c;
}
// Радужный отлив — только у краёв, как на стекле цветка
vec3 film(float c){return .62+.38*cos(6.2832*(1.4*(1.-c)+vec3(0.,.33,.67))+1.1);}

vec3 backdrop(vec2 uv){
  vec2 st=(uv-.5)/bayAspect/bgZoom+.5;
  st.y=1.-st.y;
  vec3 c=texture2D(bay,clamp(st,0.,1.)).rgb;
  c*=mix(.42,.86,smoothstep(1.1,.2,length((uv-vec2(.62,.5))*vec2(1.,1.4))));
  vec2 k=(uv-.5)*vec2(res.x/res.y,1.);
  vec3 deep=mix(vec3(.10,.06,.26),vec3(.006,.010,.035),smoothstep(.0,.95,length(k)));
  return mix(c,deep,bgMix);
}

// Единый материал: светлый металл со стеклянной толщей — отражает софтбоксы, чуть пропускает свет
const vec3 TINT=vec3(.80,.84,.95);

vec3 trace(vec2 lens, vec2 frag){
  vec3 rd=normalize(fw*fov+rt*lens.x+up*lens.y);
  vec3 bg=backdrop(frag);
  vec3 C=vec3(-.18,.70,-.05);vec3 oc=ro-C;float B=dot(oc,rd),cc=dot(oc,oc)-2.*2.;float disc=B*B-cc;
  vec3 col=vec3(0.),through=vec3(1.);vec2 bend=vec2(0.);float hitAny=0.;
  if(disc>0.){
    float t=max(0.,-B-sqrt(disc)),tEnd=-B+sqrt(disc);
    vec3 dir=rd,pos=ro+dir*t;
    for(int layer=0;layer<3;layer++){
      vec2 h=vec2(0.);bool hit=false;
      for(int i=0;i<120;i++){
        h=map(pos);float d=abs(h.x);
        if(d<.0007*(1.+t*.5)){hit=true;break;}
        float st=d*.85;t+=st;pos+=dir*st;
        if(t>tEnd)break;
      }
      if(!hit)break;
      hitAny=1.;
      vec3 n=normal(pos);
      if(dot(n,dir)>0.)n=-n;
      float id=h.y;
      // бороздки пластинки меняют только нормаль, цвет общий
      if(id==2.){
        vec3 q=pos-vec3(0.,.354,0.);float r=length(q.xz);
        vec2 radial=q.xz/max(r,.001);
        float g=(sin(r*780.)*.10*smoothstep(1.6,.5,t)+smoothstep(.85,1.,fract(r*16.))*.06)*step(.16,r);
        n=normalize(n+vec3(radial.x,0.,radial.y)*g);
      }
      float cosi=clamp(-dot(n,dir),0.,1.);
      float fres=.48+.52*pow(1.-cosi,5.);
      vec3 R=reflect(dir,n);
      float ao=layer==0?occlusion(pos,n):1.;
      vec3 refl=env(R)*TINT*ao;
      // анизотропный блик пластинки — светлые клинья, как у настоящего винила
      if(id==2.||id==3.){
        vec3 q=pos-vec3(0.,.354,0.);float ang=atan(q.z,q.x);
        float wedge=pow(abs(cos(ang-atan(dir.z,dir.x)-.4)),18.)*.8;
        refl+=vec3(.9,.95,1.)*wedge*.45*ao;
      }
      if(id==3.){
        vec3 q=pos-vec3(0.,.354,0.);
        vec2 l=rot(spin)*q.xz/.155;
        float ink=texture2D(label,l*.5+.5).a;
        refl*=1.-.45*ink;   // надпись выгравирована: матовее, без цвета
      }
      refl+=film(cosi)*pow(1.-cosi,3.)*.6*ao;
      col+=through*fres*refl*1.3;
      through*=(1.-fres)*.72*TINT;
      vec3 nd=refract(dir,n,.85);
      if(dot(nd,nd)<.5)nd=R;
      bend+=(nd.xy-dir.xy)*.4;
      dir=normalize(mix(dir,nd,.3));
      pos+=dir*.004;t+=.004;
      if(max(through.r,max(through.g,through.b))<.04)break;
    }
  }
  vec2 off=bend*.05;
  vec3 back=vec3(backdrop(frag+off*1.2).r,backdrop(frag+off).g,backdrop(frag+off*.8).b);
  back=mix(bg,back,hitAny);
  col+=through*back;
  vec3 cen=vec3(0.,.354,0.)-ro;float along=dot(cen,rd);
  if(glow>0.&&along>0.){
    float miss=length(cen-rd*along)/max(.02,along);
    col+=vec3(.78,.68,1.)*glow*exp(-miss*miss*1800./(1.+glow*glow*70.))*2.4;
    col=mix(col,vec3(.85,.8,1.),clamp((glow-.75)*4.,0.,1.)*exp(-miss*miss*40.));
  }
  return col;
}

void main(){
  vec2 frag=v*.5+.5;
  vec2 px=vec2(1./res.y,1./res.y);
  vec2 sc=v*vec2(res.x/res.y,1.)-vec2(shift,0.);
  vec3 col=trace(sc,frag);
  // сглаживание: дополнительные лучи со смещением на полпикселя, если видеокарта успевает
  if(quality>1.5){
    vec2 o=px*.5;
    col+=trace(sc+vec2(o.x,o.y),frag);
    if(quality>2.5){col+=trace(sc+vec2(-o.x,o.y),frag)+trace(sc+vec2(o.x,-o.y),frag);col/=4.;}
    else col/=2.;
  }
  col+=(fract(sin(dot(gl_FragCoord.xy,vec2(12.9898,78.233)))*43758.5453)-.5)/255.;
  gl_FragColor=vec4(pow(col,vec3(.92)),1.);
}
`;

  const prog = gl.createProgram();
  for (const [type, src] of [[gl.VERTEX_SHADER, VS], [gl.FRAGMENT_SHADER, FS]]) {
    const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) { console.warn(gl.getShaderInfoLog(s)); return null; }
    gl.attachShader(prog, s);
  }
  gl.linkProgram(prog);
  if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) { console.warn(gl.getProgramInfoLog(prog)); return null; }
  gl.useProgram(prog);
  const buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, buf);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
  const ap = gl.getAttribLocation(prog, 'p'); gl.enableVertexAttribArray(ap); gl.vertexAttribPointer(ap, 2, gl.FLOAT, false, 0, 0);
  const U = {}; for (const n of ['res', 'ro', 'fw', 'rt', 'up', 'fov', 'spin', 'time', 'glow', 'shift', 'bgZoom', 'armLift', 'quality', 'bay', 'label', 'bayAspect', 'bgMix']) U[n] = gl.getUniformLocation(prog, n);

  function texture(unit, source) {
    gl.activeTexture(gl.TEXTURE0 + unit);
    const tx = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, tx);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
    return tx;
  }
  // Этикетка пластинки рисуется на холсте один раз
  const lc = document.createElement('canvas'); lc.width = lc.height = 512;
  const g = lc.getContext('2d'); g.translate(256, 256);
  // только «гравировка»: в шейдере надпись делает металл матовее, цвет остаётся общим
  g.strokeStyle = '#13204a'; g.fillStyle = '#13204a'; g.lineWidth = 5;
  for (const r of [238, 222, 70]) { g.beginPath(); g.arc(0, 0, r, 0, 2 * PI); g.stroke(); }
  g.textAlign = 'center'; g.textBaseline = 'middle';
  g.font = '900 italic 92px Arial'; g.fillText('ORBIT', 0, -122);
  g.font = 'bold 26px Arial'; g.fillText('S H I O S A I', 0, 140);
  g.font = 'bold 22px Arial'; g.fillText('33 ⅓', -150, 8); g.fillText('STEREO', 150, 8);
  g.font = '30px Arial'; g.fillText('潮騒', 0, 188);
  texture(1, lc); gl.uniform1i(U.label, 1);
  gl.uniform1i(U.bay, 0);
  let bayW = 16, bayH = 10;
  gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([6, 18, 43, 255]));
  const img = new Image();
  img.onload = () => { bayW = img.width; bayH = img.height; texture(0, img); };
  img.src = backdrop;

  // Камера: сферические координаты вокруг центра пластинки
  const RC = [0, .354, 0];
  function camera(p, mx, my, aspect) {
    const approach = ease(.06, .40, p), turn = ease(.36, .64, p), dive = ease(.60, .93, p);
    // покой: граммофон справа, взгляд на три четверти сверху
    let radius = mix(aspect < 1 ? 3.6 : 3.0, 1.45, approach), elev = mix(.37, .43, approach), az = mix(.70, .66, approach);
    let look = [mix(-.26, 0, approach), mix(aspect < 1 ? 1.25 : .70, .362, approach), mix(-.18, 0, approach)];
    elev = mix(elev, PI / 2 - .004, turn); az = mix(az, 0, turn); radius = mix(radius, 1.12, turn);
    radius = mix(radius, .045, dive * dive * (3 - 2 * dive));
    // параллакс мыши затухает при приближении
    const calm = 1 - approach;
    az += mx * .22 * calm; elev += -my * .10 * calm;
    const ce = cos(elev), ro = [RC[0] + radius * ce * sin(az), RC[1] + radius * sin(elev), RC[2] + radius * ce * cos(az)];
    let fw = [look[0] - ro[0], look[1] - ro[1], look[2] - ro[2]];
    let l = hypot(...fw); fw = fw.map(x => x / l);
    const top = ease(1.05, 1.5, elev);
    let upv = [-sin(az) * top, 1 - top, -cos(az) * top];
    let rt = [fw[1] * upv[2] - fw[2] * upv[1], fw[2] * upv[0] - fw[0] * upv[2], fw[0] * upv[1] - fw[1] * upv[0]];
    l = hypot(...rt) || 1; rt = rt.map(x => x / l);
    const u = [rt[1] * fw[2] - rt[2] * fw[1], rt[2] * fw[0] - rt[0] * fw[2], rt[0] * fw[1] - rt[1] * fw[0]];
    const fov = mix(mix(2.35, 2.05, approach), 1.05, dive);   // фокусное расстояние: меньше — шире угол
    const wide = aspect > 1.05;
    const shift = wide ? mix(.92 * min(aspect, 1.9) / 1.78, 0, approach) : 0;
    return {ro, fw, rt, up: u, fov, shift, dive, turn, approach};
  }

  let spinAngle = 0, last = 0, lift = 0;
  return function draw(t, p, mx, my, playing, scale, aa = 1) {
    const w = canvas.clientWidth, h = canvas.clientHeight;
    const W = max(2, Math.round(w * scale)), H = max(2, Math.round(h * scale));
    if (canvas.width !== W || canvas.height !== H) { canvas.width = W; canvas.height = H; gl.viewport(0, 0, W, H); }
    const dt = min(.1, max(0, t - last)); last = t;
    const cam = camera(p, mx, my, W / H);
    // пластинка крутится всегда; с музыкой — 33⅓ об/мин, при нырке разгоняется
    const rpm = (playing ? 33.3 : 12) + 160 * cam.dive * cam.dive;
    spinAngle += dt * rpm / 60 * 2 * PI;
    lift += ((playing ? 0 : .035) - lift) * min(1, dt * 3);
    gl.uniform2f(U.res, W, H);
    gl.uniform3fv(U.ro, cam.ro); gl.uniform3fv(U.fw, cam.fw); gl.uniform3fv(U.rt, cam.rt); gl.uniform3fv(U.up, cam.up);
    gl.uniform1f(U.fov, cam.fov); gl.uniform1f(U.spin, spinAngle); gl.uniform1f(U.time, t);
    gl.uniform1f(U.glow, ease(.70, .97, p)); gl.uniform1f(U.shift, cam.shift);
    gl.uniform1f(U.bgZoom, 1 + .35 * cam.approach); gl.uniform1f(U.armLift, lift); gl.uniform1f(U.quality, aa); gl.uniform1f(U.bgMix, cam.turn);
    // фон заполняет кадр как object-fit: cover
    const ia = bayW / bayH, ca = W / H;
    gl.uniform2f(U.bayAspect, ca > ia ? 1 : ia / ca, ca > ia ? ca / ia : 1);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  };
}
