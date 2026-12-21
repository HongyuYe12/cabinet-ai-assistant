const imageCanvas=document.querySelector('#image-canvas'),maskCanvas=document.querySelector('#mask-canvas');
const imageCtx=imageCanvas.getContext('2d'),maskCtx=maskCanvas.getContext('2d',{willReadFrequently:true});
const select=document.querySelector('#sample-select'),statusEl=document.querySelector('#status'),stack=document.querySelector('#canvas-stack');
const COLORS=['transparent','#1e293b','#f59e0b','#0ea5e9','#bbf7d0'];
let samples=[],index=0,currentClass=1,drawing=false,dirty=false,history=[];

init().catch(error=>setStatus(error.message,'error'));
async function init(){const response=await fetch('/api/annotation/samples');if(!response.ok)throw new Error('标注服务未启用，请使用 run-annotator.ps1 启动。');samples=await response.json();if(!samples.length)throw new Error('没有找到可标注样本。');renderSelect();await loadSample(0);}
function renderSelect(){select.innerHTML=samples.map((sample,i)=>`<option value="${i}">${sample.verified?'✓ ':''}${sample.id}</option>`).join('');updateProgress();}
async function loadSample(nextIndex){if(dirty&&!confirm('当前修改尚未保存，确定切换图片吗？')){select.value=index;return;}index=(nextIndex+samples.length)%samples.length;select.value=index;history=[];dirty=false;setStatus('正在载入图片…');const id=samples[index].id;const [image,mask]=await Promise.all([loadImage(`/api/annotation/image/${id}`),loadImage(`/api/annotation/mask/${id}`)]);imageCtx.clearRect(0,0,768,768);imageCtx.drawImage(image,0,0,768,768);maskCtx.clearRect(0,0,768,768);maskCtx.drawImage(mask,0,0,768,768);makeBackgroundTransparent();setStatus(samples[index].verified?'已载入人工审核标签，可继续修改。':'已载入自动伪标签，请逐项复核。');}
function loadImage(src){return new Promise((resolve,reject)=>{const img=new Image();img.onload=()=>resolve(img);img.onerror=()=>reject(new Error('图片载入失败'));img.src=`${src}?t=${Date.now()}`;});}
function makeBackgroundTransparent(){const data=maskCtx.getImageData(0,0,768,768);for(let i=0;i<data.data.length;i+=4){if(data.data[i]>235&&data.data[i+1]>235&&data.data[i+2]>235)data.data[i+3]=0;}maskCtx.putImageData(data,0,0);}
function point(event){const rect=maskCanvas.getBoundingClientRect();return{x:(event.clientX-rect.left)*768/rect.width,y:(event.clientY-rect.top)*768/rect.height};}
function paint(event){const p=point(event),size=Number(document.querySelector('#brush-size').value);maskCtx.save();maskCtx.beginPath();maskCtx.arc(p.x,p.y,size/2,0,Math.PI*2);if(currentClass===0){maskCtx.globalCompositeOperation='destination-out';maskCtx.fillStyle='#000';}else{maskCtx.globalCompositeOperation='source-over';maskCtx.fillStyle=COLORS[currentClass];}maskCtx.fill();maskCtx.restore();dirty=true;}
maskCanvas.addEventListener('pointerdown',event=>{history.push(maskCtx.getImageData(0,0,768,768));if(history.length>20)history.shift();drawing=true;maskCanvas.setPointerCapture(event.pointerId);paint(event);});
maskCanvas.addEventListener('pointermove',event=>{if(drawing)paint(event);});
maskCanvas.addEventListener('pointerup',()=>drawing=false);maskCanvas.addEventListener('pointercancel',()=>drawing=false);
document.querySelectorAll('#classes button').forEach(button=>button.addEventListener('click',()=>chooseClass(Number(button.dataset.class))));
function chooseClass(value){currentClass=value;document.querySelectorAll('#classes button').forEach(button=>button.classList.toggle('active',Number(button.dataset.class)===value));}
document.querySelector('#undo').addEventListener('click',undo);function undo(){const state=history.pop();if(state){maskCtx.putImageData(state,0,0);dirty=true;setStatus('已撤销上一步。');}}
document.querySelector('#save').addEventListener('click',save);async function save(){const id=samples[index].id;setStatus('正在保存…');const response=await fetch(`/api/annotation/mask/${id}`,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({image:maskCanvas.toDataURL('image/png')})});const payload=await response.json().catch(()=>({}));if(!response.ok){setStatus(payload.message||'保存失败','error');return;}samples[index].verified=true;dirty=false;renderSelect();select.value=index;setStatus('保存成功：已写入 masks_verified。','success');}
select.addEventListener('change',()=>loadSample(Number(select.value)));document.querySelector('#previous').addEventListener('click',()=>loadSample(index-1));document.querySelector('#next').addEventListener('click',()=>loadSample(index+1));
bindRange('brush-size','brush-output',value=>`${value} px`);bindRange('opacity','opacity-output',value=>`${value}%`,value=>maskCanvas.style.opacity=value/100);bindRange('zoom','zoom-output',value=>`${value}%`,value=>{stack.style.width=`${768*value/100}px`;stack.style.height=`${768*value/100}px`;});
function bindRange(inputId,outputId,format,apply=()=>{}){const input=document.querySelector(`#${inputId}`),output=document.querySelector(`#${outputId}`);const update=()=>{output.value=format(input.value);apply(Number(input.value));};input.addEventListener('input',update);update();}
function updateProgress(){const done=samples.filter(sample=>sample.verified).length;document.querySelector('#progress').textContent=`已审核 ${done} / ${samples.length}`;}
function setStatus(message,type=''){statusEl.textContent=message;statusEl.className=`status ${type}`;}
document.addEventListener('keydown',event=>{if(event.ctrlKey&&event.key.toLowerCase()==='z'){event.preventDefault();undo();return;}if(event.key>='0'&&event.key<='4')chooseClass(Number(event.key));if(event.key==='ArrowLeft')loadSample(index-1);if(event.key==='ArrowRight')loadSample(index+1);});
window.addEventListener('beforeunload',event=>{if(dirty){event.preventDefault();event.returnValue='';}});
