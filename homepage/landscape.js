(()=>{
const root=document.documentElement, button=document.querySelector('#theme'), scene=document.querySelector('.scene')
const motion=matchMedia('(prefers-reduced-motion: reduce)'), moon=button.innerHTML
let dark=false
try{dark=localStorage.getItem('ink-theme')==='night'}catch{}
const W=2172,H=724, pi=Math.PI, sin=Math.sin
function canvas(w,h){let c=document.createElement('canvas');c.width=w;c.height=h;return c}
const back=document.querySelector('#back'),air=document.querySelector('#air'),ctx=air.getContext('2d')
let loaded=false, visible=true, sprite, source=new Image(),last=0,frame
const clamp=x=>Math.max(0,Math.min(1,x))
function apply(){
 root.classList.toggle('dark',dark)
 button.innerHTML=dark?'<svg width="21" height="21" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"><circle cx="12" cy="12" r="4"/><path d="M12 1v3m0 16v3M1 12h3m16 0h3M4 4l2 2m12 12 2 2M4 20l2-2M18 6l2-2"/></svg>':moon
 button.setAttribute('aria-pressed',String(dark));button.title=dark?'切换到日景':'切换到月夜'
 if(loaded){paint();draw(performance.now())}
}
button.onclick=()=>{dark=!dark;apply();try{localStorage.setItem('ink-theme',dark?'night':'day')}catch{}}
apply()
function paint(){
 const w=back.width=W*2,h=back.height=H*2,c=back.getContext('2d')
 c.drawImage(source,0,0,w,h)
 // Isolate the boat and its reflection, filling the narrow gap from adjacent water.
 const patch=c.getImageData(2304,1130,232,170),boat=patch.data
 sprite=canvas(232,170)
 for(let y=0;y<170;y++)for(let x=0;x<232;x++){
  const i=(y*232+x)*4
  const difference=Math.max(0,boat[i]-boat[i+1])
  boat[i+3]=255*clamp((248-boat[i]+difference)/238)*clamp((170-y)/28)
  boat[i]=dark?3:12;boat[i+1]=dark?10:12;boat[i+2]=dark?17:14
 }
 sprite.getContext('2d').putImageData(patch,0,0)
 const water=c.getImageData(2072,1130,696,170),d=water.data
 for(let y=0;y<170;y++)for(let x=0;x<232;x++){
  const i=(y*696+x+232)*4
  const a=clamp(Math.min(x,231-x)/11)*clamp((170-y)/17),f=x/232
  for(let k=i;k<i+3;k++)d[k]+=a*((1-f)*d[k-928]+f*d[k+928]-d[k])
 }
 c.putImageData(water,2072,1130)
 if(dark){
  const area=c.getImageData(0,0,w,h),p=area.data
  for(let y=0;y<h;y++)for(let x=1220;x<w;x++){
   const k=(y*w+x)*4, l=p[k+1]/255,dx=x-2826,dy=y-382
   const r=Math.sqrt(dx*dx+dy*dy),halo=1/(1+r*r/52000)
   const fog=clamp((y-310)/850),light=(.14+.52*fog+.48*halo)*l**3.8
   const f=clamp((x-1220)/1050),tone=clamp((82-r)/3)
   const glow=clamp((p[k]-p[k+1])/40)*clamp((88-r)/5)
   const a=Math.max(tone,glow),lum=231+20*l
   p[k]=(1-a)*(5+9*l+f*(light*118-9))+a*lum
   p[k+1]=(1-a)*(12+13*l+f*(light*148-8))+a*(lum+2)
   p[k+2]=(1-a)*(18+17*l+f*(light*164-2))+a*(lum-7)
  }
  c.putImageData(area,0,0)
  const wash=c.createLinearGradient(1200,0,2220,0);wash.addColorStop(0,'#0e1923');wash.addColorStop(1,'#0e192300');c.fillStyle=wash;c.fillRect(0,0,2220,h)
 }
 scene.classList.add('ready')
}
let seed=79
function rand(){seed=(1664525*seed+1013904223)>>>0;return seed/4294967296}
function mist(){
 const cloud=canvas(760,145),c=cloud.getContext('2d')
 for(let j=0;j<310;j++){
  const x=85+rand()*590,y=76+(rand()-.5)*53+14*sin(x/80),r=15+rand()*64
  const g=c.createRadialGradient(x,y,0,x,y,r);g.addColorStop(0,'#ffffff25');g.addColorStop(1,'#ffffff00')
  c.fillStyle=g;c.fillRect(x-r,y-r,2*r,2*r)
 }
 return cloud
}
const haze=mist(),glints=Array.from({length:42},()=>[rand(),rand(),rand()])
const ridges=[
 [1280,243,'h = ridge(x, t);'],[1371,384,'return peak(x);'],
 [1575,205,'y += sin(t) * h;'],[1707,250,'ink *= 1 - fog;']
]
const bands=canvas(320,120),bc=bands.getContext('2d')
function echo(c,t){
 const idx=Math.floor(t/7)%ridges.length,u=t%7
 if(u>2.65)return
 const [x,y,line]=ridges[idx]
 c.save()
 const v=u/2.65,scan=9+38*v,step=Math.floor(u*8)
 bc.setTransform(2,0,0,2,0,0);bc.clearRect(0,0,160,60)
 bc.font='9px monospace'
 for(let j=-1;j<=1;j++){
  const row=scan+j*10,offset=5*sin(step*2+j)
  bc.fillStyle=dark?'#90acc7':'#fffaf2'
  bc.globalAlpha=j===0?.42:.21
  bc.fillRect(20+offset,row-7,110+offset,7.8)
  bc.fillStyle=dark?'#edf5ff':'#111a22'
  bc.globalAlpha=j===0?.96:.6
  bc.fillText(['z = noise(x, y);',line,'p.y += sin(x) * a;'][j+1],31+offset,row)
  for(let k=0;k<22;k++)bc.fillRect(80+66*sin(k*43+step+j),row-4+4*sin(k*9+step),1+k%3,1)
 }
 bc.globalAlpha=1;bc.globalCompositeOperation='destination-in'
 bc.drawImage(ridges[idx].mask,0,0,160,60)
 bc.globalCompositeOperation='source-over'
 c.globalAlpha=.85*sin(pi*v)**2*(.85+.15*sin(step*4))
 c.drawImage(bands,x-80,y-30,160,60)
 c.restore()
}
function maskRidges(){
 for(const r of ridges){
  const [x,y]=r,m=r.mask=canvas(320,120),g=m.getContext('2d')
  g.drawImage(source,(x-80)*2,(y-30)*2,320,120,0,0,320,120)
  const a=g.getImageData(0,0,320,120)
  for(let i=0;i<a.data.length;i+=4)
   a.data[i+3]=255*clamp((235-a.data[i])/95)*clamp((160-Math.abs(i/4%320-160))/64)
  g.putImageData(a,0,0)
 }
}
function draw(ms){
 if(!loaded)return
 const t=motion.matches?0:ms/1000,c=ctx
 c.setTransform(air.width/W,0,0,air.height/H,0,0);c.clearRect(0,0,W,H)
 for(const [x,y,w,h,rate] of [[810,290,740,130,.16],[1200,226,900,144,-.11],[876,434,760,145,.21],[1280,380,690,142,-.18]]){
  c.globalAlpha=dark?.19:.51
  c.drawImage(haze,x+105*sin(t*rate+x),y+9*sin(t*.2+y),w,h)
 }
 if(dark){
  c.fillStyle='#ffeed0'
  for(const [a,b,d] of glints){
   c.globalAlpha=.16+.18*(.5+.5*sin(t*1.7+a*62))
   c.fillRect(1410+(a-.5)*(39+178*b)+sin(t*d+66*b)*9,579+b*102,4+d*26,.8+b)
  }
 }
 c.globalAlpha=1
 const drift=4*sin(t*.44),lift=1.75*sin(t*1.39)+.45*sin(t*2.7)
 c.save();c.translate(1209+drift,599+lift);c.rotate(.014*sin(t*1.39+.7))
 c.drawImage(sprite,0,0,232,68,-57,-34,116,34)
 for(let i=68;i<170;i+=2)c.drawImage(sprite,0,i,232,2,-57+1.6*sin(i*.37+t*2)*clamp((i-68)/21),i/2-34,116,1.08)
 c.restore()
 if(!motion.matches)echo(c,t)
 c.globalAlpha=1
}
function loop(ms){if(!visible||motion.matches||document.hidden)return
 if(ms-last>40){draw(ms);last=ms}frame=requestAnimationFrame(loop)}
function restart(){cancelAnimationFrame(frame);draw(performance.now());frame=requestAnimationFrame(loop)}
function size(){air.width=Math.min(3260,Math.ceil(scene.clientWidth*Math.min(devicePixelRatio,2)));air.height=Math.round(air.width/3);restart()}
new ResizeObserver(size).observe(scene)
new IntersectionObserver(([e])=>{visible=e.isIntersecting;restart()}).observe(scene)
motion.addEventListener('change',restart);document.addEventListener('visibilitychange',restart)
source.onload=()=>{maskRidges();loaded=true;paint();size()};source.src='/mountains.webp'
const ink=canvas(innerWidth,innerHeight),ic=ink.getContext('2d')
ink.id='ink';ink.setAttribute('aria-hidden','true');document.body.append(ink)
addEventListener('resize',()=>{ink.width=innerWidth;ink.height=innerHeight})
let effects=[],job=0,prev=-100
function add(e,click){
 const now=performance.now()
 if(motion.matches||(!click&&(e.pointerType==='touch'||now-prev<50)))return
 prev=now;effects.push({x:e.clientX,y:e.clientY,t:now,click})
 if(effects.length>32)effects.shift()
 if(!job)job=requestAnimationFrame(renderInk)
}
function renderInk(now){
 ic.clearRect(0,0,ink.width,ink.height)
 effects=effects.filter(o=>now-o.t<(o.click?1450:1000))
 const col=dark?'198,222,229':'46,58,56'
 for(const o of effects){
  const u=Math.max(0,now-o.t)/(o.click?1450:1000),r=9+42*Math.sqrt(u)
  const g=ic.createRadialGradient(o.x,o.y,0,o.x,o.y,r)
  g.addColorStop(0,'rgba('+col+','+(1-u)**2*.087+')')
  g.addColorStop(.55,'rgba('+col+','+(1-u)**2*.038+')')
  g.addColorStop(1,'rgba('+col+',0)')
  ic.fillStyle=g;ic.fillRect(o.x-r,o.y-r,r*2,r*2)
  if(o.click)for(let k=0;k<3;k++){
   const h=u-k*.125;if(h<=0)continue
   ic.beginPath();ic.ellipse(o.x,o.y,88.2*Math.sqrt(h),34.2*Math.sqrt(h),0,0,2*pi)
   ic.strokeStyle='rgba('+col+','+.42*(1-u)**2+')';ic.lineWidth=1.35-u;ic.stroke()
  }
 }
 job=effects.length?requestAnimationFrame(renderInk):0
}
document.addEventListener('pointermove',e=>add(e,false),{passive:true})
document.addEventListener('click',e=>{if(e.detail)add(e,true)},true)
})()
