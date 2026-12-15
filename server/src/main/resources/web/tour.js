// Координаты камеры в Blender, те же, что в Orbit.blend. Направление на сцену +Y.
function createTour(canvas, reduce) {
  const cams=[[0,-5,1.6],[3,-11,1.6],[0,-17.5,5.6]], names=['stage','parterre','balcony'];
  const gl=canvas.getContext('webgl',{alpha:false,antialias:false,preserveDrawingBuffer:true});
  let yaw=0,pitch=0,mode=2,loaded=false,serial=0,draw=()=>{},dirty=true,active=false;
  const video=document.createElement('video');
  video.muted=true; video.loop=true; video.playsInline=true; video.preload='none';
  video.src=art('loop.mp4');
  // Проекция на процессоре, когда WebGL отключён. Пересчитываем геометрию
  // только при повороте камеры. Для видео запоминаем адреса пикселей экрана.
  function software(){
    const out=canvas.getContext('2d',{alpha:false});
    const src=document.createElement('canvas'),panel=document.createElement('canvas');
    const a=src.getContext('2d',{willReadFrequently:true}),b=panel.getContext('2d',{willReadFrequently:true});
    panel.width=480;panel.height=270;
    let pixels,frame,rgba,map,targets,count=0;
    put=img=>{
      src.width=img.width;src.height=img.height;a.drawImage(img,0,0);
      pixels=new Uint32Array(a.getImageData(0,0,src.width,src.height).data.buffer);
    };
    draw=now=>{
      if(dirty){
        const W=canvas.clientWidth,H=canvas.clientHeight,scale=Math.min(1.25,1240/Math.max(W,H));
        const w=canvas.width=Math.round(W*scale),h=canvas.height=Math.round(H*scale);
        frame=out.createImageData(w,h);rgba=new Uint32Array(frame.data.buffer);
        map=new Uint32Array(w*h);targets=new Uint32Array(w*h);count=0;
        const cy=Math.cos(yaw),sy=Math.sin(yaw),cp=Math.cos(pitch),sp=Math.sin(pitch);
        const f=[.77,.61,.61][mode]*Math.min(2,Math.max(1,1.48*h/w));
        const [ex,ey,ez]=cams[mode],tw=src.width,th=src.height;
        for(let j=0,n=0;j<h;j++){
          const v=f*(1-(j*2+1)/h),y=cp-v*sp,z=sp+v*cp;
          for(let i=0;i<w;i++,n++){
            const u=f*(2*i+1-w)/h,rx=u*cy+y*sy,ry=y*cy-u*sy;
            const tx=(tw*(.5+Math.atan2(rx,ry)/6.283185307))&(tw-1);
            const ty=Math.min(th-1,Math.floor(th*(.5-Math.atan2(z,Math.sqrt(y*y+u*u))/Math.PI)));
            rgba[n]=pixels[ty*tw+tx];
            if(ry<=0)continue;
            const d=(5.54-ey)/ry,px=(ex+rx*d)/9.84+.5,py=.5-(ez+d*z-5.91)/5.535;
            if(px>0&&px<1&&py>0&&py<1){
              targets[count]=n;map[count++]=Math.floor(px*480)+480*Math.floor(py*270);
            }
          }
        }
      }
      if(count){
        if(video.readyState>=2&&!video.paused)b.drawImage(video,0,0,480,270);
        else {
          const t=reduce?0:now*.001;
          b.fillStyle='#280e30';b.fillRect(0,0,480,270);
          for(let j=0;j<90;j++){
            const x=j*5.4,y=(j*31+t*(27+j%7*9))%320;
            b.fillStyle='#fb65a277';b.fillRect(x,y-48,1,46);b.fillStyle='#ffd28c';b.fillRect(x,y,2,4);
          }
          b.shadowColor='#ff6688';b.shadowBlur=15;b.strokeStyle='#ffcb95';b.lineWidth=4;
          b.beginPath();b.arc(240,135,72+4*Math.sin(t*4),0,Math.PI*2);b.stroke();b.shadowBlur=0;
        }
        const data=new Uint32Array(b.getImageData(0,0,480,270).data.buffer);
        for(let i=0;i<count;i++)rgba[targets[i]]=data[map[i]];
      }
      out.putImageData(frame,0,0);
    };
  }
  let put;
  if(gl){
    const program=gl.createProgram();
    function shader(type,source){
      const sh=gl.createShader(type);gl.shaderSource(sh,source);gl.compileShader(sh);
      if(!gl.getShaderParameter(sh,gl.COMPILE_STATUS))throw Error(gl.getShaderInfoLog(sh));
      gl.attachShader(program,sh);
    }
    shader(gl.VERTEX_SHADER,'attribute vec2 p;varying vec2 uv;void main(){uv=p;gl_Position=vec4(p,0.,1.);}');
    shader(gl.FRAGMENT_SHADER,`precision highp float;
      varying vec2 uv;
      uniform sampler2D pano,clip;
      uniform vec3 eye;
      uniform vec4 lens;
      uniform float time;
      void main(){
        float cy=cos(lens.x),sy=sin(lens.x),cp=cos(lens.y),sp=sin(lens.y);
        vec3 ray=normalize(vec3(uv.x*lens.z,1.,uv.y*lens.w));
        ray.yz=mat2(cp,sp,-sp,cp)*ray.yz;
        ray.xy=mat2(cy,-sy,sy,cy)*ray.xy;
        vec2 st=vec2(0.5+atan(ray.x,ray.y)/6.2831853,0.5-asin(ray.z)/3.14159265);
        vec3 col=texture2D(pano,st).rgb;
        if(ray.y>0.){
          vec3 q=eye+ray*((5.54-eye.y)/ray.y);
          vec2 pos=vec2(q.x/9.84+.5,.5-(q.z-5.91)/5.535);
          if(min(pos.x,pos.y)>0. && max(pos.x,pos.y)<1.){
            if(time<0.)col=texture2D(clip,pos).rgb;
            else{
              vec2 v=(pos-.5)*vec2(1.78,1.);
              float ring=abs(length(v)-.24-.008*sin(6.*atan(v.y,v.x)+time*2.));
              float x=floor(pos.x*160.);
              float f=fract(pos.y-time*.28+fract(sin(x*7.12)*891.));
              col=vec3(.2,.026,.13)+vec3(1.,.32,.05)*(1.7*exp(-ring*62.)+.55*pow(f,15.));
            }
          }
        }
        gl_FragColor=vec4(col,1.);
      }`);
    gl.linkProgram(program);gl.useProgram(program);
    const buf=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,buf);
    gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,3,-1,-1,3]),gl.STATIC_DRAW);
    const a=gl.getAttribLocation(program,'p');gl.enableVertexAttribArray(a);gl.vertexAttribPointer(a,2,gl.FLOAT,false,0,0);
    const uniform=n=>gl.getUniformLocation(program,n);
    const lens=uniform('lens'),eye=uniform('eye'),time=uniform('time');
    for(let i=0;i<2;i++){
      gl.activeTexture(gl.TEXTURE0+i);gl.bindTexture(gl.TEXTURE_2D,gl.createTexture());
      for(const p of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T])gl.texParameteri(gl.TEXTURE_2D,p,i?gl.CLAMP_TO_EDGE:gl.REPEAT);
      gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR);
      gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,1,1,0,gl.RGBA,gl.UNSIGNED_BYTE,new Uint8Array([0,0,0,255]));
      gl.uniform1i(uniform(i?'clip':'pano'),i);
    }
    put=img=>{gl.activeTexture(gl.TEXTURE0);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,img)};
    draw=now=>{
      const w=canvas.clientWidth,h=canvas.clientHeight,scale=Math.min(1.6,devicePixelRatio,1800/Math.max(w,h));
      if(canvas.width!==Math.round(w*scale)||canvas.height!==Math.round(h*scale)){
        canvas.width=Math.round(w*scale);canvas.height=Math.round(h*scale);gl.viewport(0,0,canvas.width,canvas.height);
      }
      const f=[.77,.61,.61][mode]*Math.min(2,Math.max(1,1.48*h/w));
      gl.uniform4f(lens,yaw,pitch,f*w/h,f);gl.uniform3fv(eye,cams[mode]);
      if(video.readyState>=2 && !reduce && !video.paused){
        gl.activeTexture(gl.TEXTURE1);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,video);
        gl.uniform1f(time,-1);
      }else gl.uniform1f(time,reduce?0:now/1000);
      gl.drawArrays(gl.TRIANGLES,0,3);
    };
  }else software();
  function center(){yaw=[0,-.18,0][mode];pitch=[.35,.144,-.042][mode];dirty=true}
  function choose(i){
    const id=++serial,img=new Image();
    img.onload=()=>{
      if(id!==serial)return;
      put(img);mode=i;center();loaded=true;
      document.querySelectorAll('#views button').forEach((b,j)=>{b.classList.toggle('on',i===j);b.setAttribute('aria-pressed',i===j)});
    };
    img.onerror=()=>{document.querySelector('#gesture').textContent='Не удалось загрузить панораму. Выбери точку ещё раз.'};
    img.src=art(names[i]+'.jpg');
  }
  document.querySelectorAll('#views button').forEach((b,i)=>b.onclick=e=>{
    if(e.isTrusted)goRoom(true);
    choose(i);
  });
  document.querySelector('#center').onclick=center;
  let drag=null;
  canvas.onpointerdown=e=>{canvas.setPointerCapture(e.pointerId);drag=e};
  canvas.onlostpointercapture=()=>drag=null;
  canvas.onpointermove=e=>{
    if(!drag)return;
    yaw-=(e.clientX-drag.clientX)*.004;pitch=Math.max(-1.35,Math.min(1.35,pitch+(e.clientY-drag.clientY)*.003));drag=e;dirty=true;
  };
  canvas.onkeydown=e=>{
    if(!e.key.startsWith('Arrow'))return;e.preventDefault();
    yaw+=({ArrowRight:.12,ArrowLeft:-.12}[e.key]||0);
    pitch=Math.max(-1.35,Math.min(1.35,pitch+({ArrowUp:.09,ArrowDown:-.09}[e.key]||0)));dirty=true;
  };
  let last=0;
  addEventListener('resize',()=>dirty=true);
  return (visible,t)=>{
    if(visible!==active){
      active=visible;
      if(active){if(!serial)choose(2);if(!reduce)video.play().catch(()=>{});dirty=true}
      else video.pause();
    }
    if(active&&loaded&&(dirty||(!reduce&&t-last>39))){draw(t);dirty=false;last=t}
  };
}
