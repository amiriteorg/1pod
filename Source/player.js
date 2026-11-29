'use strict';
const $ = id => document.getElementById(id);
const audio = $('audio');
const escapeText = value => String(value ?? '').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c]);
const durationLabel = seconds => {
  const n=Math.floor(Math.max(0,Number.isFinite(seconds)?seconds:0));
  return Math.floor(n/60)+':'+String(n%60).padStart(2,'0');
};
const demo = ASSETS.demo;
const mine = [];
const themes = {violet:'Atomic violet',smoke:'Clear smoke',glacier:'Glacier'};
const accents = {blue:['#286d9b','#80bceb'],violet:['#654b91','#af99ce'],green:['#38715e','#87b39b']};
const wheelTints = {original:'Original black',ink:'Carbon',plum:'Plum'};
function preference(key,def){try{return JSON.parse(localStorage.getItem('newp3.'+key))??def;}catch{return def;}}
function savePreference(key,val){try{localStorage.setItem('newp3.'+key,JSON.stringify(val));}catch{}}
const settings={theme:preference('theme','violet'),accent:preference('accent','blue'),wheel:preference('wheel','original'),ticks:preference('ticks',false),haptics:preference('haptics',true)};
let personal=false, selectedId=demo[0].id, stack=[{name:'now',index:0}], seekMode=false, db=null, playingBlobUrl=null;
let tickContext=null, token=0, importQueue=Promise.resolve();
const library=()=>personal?mine:demo;
const track=()=>library().find(x=>x.id===selectedId);
const topPage=()=>stack[stack.length-1];
const compare=(a,b)=>a.localeCompare(b,undefined,{numeric:true,sensitivity:'base'});
function albumGroups(){
  const groups=new Map();
  for(const t of library()){
    const key=JSON.stringify([t.albumArtist||t.artist,t.album]);
    if(!groups.has(key))groups.set(key,{key,title:t.album,artist:t.albumArtist||t.artist,image:t.art,tracks:[]});
    groups.get(key).tracks.push(t);
  }
  return [...groups.values()];
}
function setNotice(value){$('notice').textContent=value;}
function applySkin(){
  const theme=themes[settings.theme]?settings.theme:'violet';
  $('device').dataset.theme=theme;$('device').dataset.wheel=settings.wheel;
  $('caseLabel').textContent=themes[theme];
  $('themeDot').style.background={violet:'#b191cb',smoke:'#898b89',glacier:'#92bbaa'}[theme];
  const [accent,light]=accents[settings.accent]||accents.blue;
  $('device').style.setProperty('--accent',accent);$('device').style.setProperty('--accentLight',light);
}
function cycle(key,choices){const seq=Object.keys(choices);settings[key]=seq[(seq.indexOf(settings[key])+1)%seq.length];savePreference(key,settings[key]);applySkin();renderScreen();}
function selectSetting(key){settings[key]=!settings[key];savePreference(key,settings[key]);renderScreen();}
function feedback(kind="tick"){
  if(settings.haptics){
    if(window.webkit?.messageHandlers?.["1Pod"])window.webkit.messageHandlers["1Pod"].postMessage(kind);
    else if(navigator.vibrate)navigator.vibrate(kind==="press"?13:6);
  }
  if(!settings.ticks)return;
  try{
    const C=window.AudioContext||window.webkitAudioContext;if(!C)return;
    tickContext ||=new C();if(tickContext.state==='suspended')tickContext.resume().catch(()=>{});
    const t=tickContext.currentTime,o=tickContext.createOscillator(),g=tickContext.createGain();
    o.frequency.value=kind==="press"?910:1600;g.gain.setValueAtTime(.035,t);g.gain.exponentialRampToValueAtTime(.0001,t+.014);
    o.connect(g);g.connect(tickContext.destination);o.start(t);o.stop(t+.016);
  }catch{}
}
function push(name,arg,index=0){stack.push({name,arg,index});seekMode=false;renderScreen();}
function home(){stack=[{name:'home',index:0}];seekMode=false;renderScreen();}
function back(){feedback();if(stack.length>1){stack.pop();renderScreen();}else if(topPage().name==='home' && track()){push('now');}else{home();}}
function progress(){
  const t=track(), d=Number.isFinite(audio.duration)?audio.duration:(t?.duration||0);
  const s=$('scrub');if(!s)return;
  s.value=d?audio.currentTime/d*1000:0;s.style.setProperty('--pct',(Number(s.value)/10)+'%');
  $('elapsed').textContent=durationLabel(audio.currentTime);$('remaining').textContent=d?'−'+durationLabel(d-audio.currentTime):'–:––';
}
function nowContent(t){
  if(!t)return emptyView('Your collection is empty.',true);
  return '<div class="now"><div class="now-strip"><span>'+ (library().indexOf(t)+1)+' of '+library().length+'</span><small>'+escapeText(t.format)+'</small></div><div class="track-block"><img src="'+t.art+'" alt=""><section><strong title="'+escapeText(t.title)+'">'+escapeText(t.title)+'</strong><span>'+escapeText(t.artist)+'</span><em>'+escapeText(t.album)+'</em></section></div><input id="scrub" class="scrub" type="range" min="0" max="1000" value="0" aria-label="Playback position"><div class="time-line"><span id="elapsed">0:00</span><span id="remaining">–:––</span></div></div>';
}
function emptyView(message,allowImport=false){return '<div class="empty">'+escapeText(message)+(allowImport?'<button data-import>＋ Add audio files</button>':'')+'</div>';}
function collectionView(p){
  const groups=albumGroups();if(!groups.length)return emptyView('Add a folder to start your album shelf.',true);
  p.index=Math.max(0,Math.min(p.index,groups.length-1));
  const a=groups[p.index],images=[-1,0,1].map(offset=>{
    const i=(p.index+offset+groups.length)%groups.length;if(offset && groups.length<2)return '';
    const v=groups[i];return '<button class="'+(offset===0?'front':offset<0?'before':'after')+'" data-album-offset="'+offset+'" aria-label="'+escapeText(v.title)+'"><img src="'+v.image+'" alt=""></button>';
  }).join('');
  return '<div class="shelf"><div class="sleeves">'+images+'</div><div class="sleeve-caption"><div><strong>'+escapeText(a.title)+'</strong><small>'+escapeText(a.artist)+'</small></div><span>'+String(p.index+1).padStart(2,'0')+' / '+String(groups.length).padStart(2,'0')+'</span></div></div>';
}
const pages={home:'1Pod',now:'Now Playing',shelf:'Album Shelf',tracks:'Songs',artists:'Artists',artist:'Artist',album:'Album',folders:'Folders',folder:'Folder',settings:'Settings',import:'Import'};
const item=(label,action,hint='›')=>({label,action,hint});
const rowFor=t=>item(t.title,()=>playTrack(t,true),t.format);
function rowsFor(p){
  switch(p.name){
    case 'home':return [item('Now Playing',()=>push('now')),item('Album Shelf',()=>push('shelf')),item('Artists',()=>push('artists')),item('Songs',()=>push('tracks')),item('Folders',()=>push('folders')),item('Import music',()=>push('import')),item('Settings',()=>push('settings'))];
    case 'tracks':return library().map(rowFor);
    case 'album':return (albumGroups().find(a=>a.key===p.arg)?.tracks||[]).slice().sort((a,b)=>(a.discNumber||1)-(b.discNumber||1)||(a.trackNumber||Infinity)-(b.trackNumber||Infinity)||compare(a.title,b.title)).map(rowFor);
    case 'artists':return [...new Set(library().map(t=>t.artist))].sort(compare).map(a=>item(a,()=>push('artist',a)));
    case 'artist':return library().filter(t=>t.artist===p.arg).map(rowFor);
    case 'folders':return [...new Set(library().map(t=>t.folder))].sort(compare).map(f=>item(f,()=>push('folder',f)));
    case 'folder':return library().filter(t=>t.folder===p.arg).map(rowFor);
    case 'settings':return [item('Shell',()=>cycle('theme',themes),themes[settings.theme]),item('LCD accent',()=>cycle('accent',accents),settings.accent),item('Wheel tint',()=>cycle('wheel',wheelTints),wheelTints[settings.wheel]),item('Click sound',()=>selectSetting('ticks'),settings.ticks?'On':'Off'),item('Haptics',()=>selectSetting('haptics'),settings.haptics?'On':'Off')];
    case 'import':return [item('Add audio files',()=>$('files').click()),item('Add folder',()=>pickFolder()),item(personal?'Open demo collection':'Open my collection',()=>switchLibrary(!personal))];
    default:return [];
  }
}
function renderScreen(){
  const p=topPage(),t=track(),isPlaying=!audio.paused;
  const title=p.name==='now' && seekMode?'Seek':p.name==='folder'||p.name==='artist'?p.arg:p.name==='album'?albumGroups().find(a=>a.key===p.arg)?.title||'Album':pages[p.name];
  $('screenHead').innerHTML='<span class="head-state" aria-label="'+(isPlaying?'Playing':'Paused')+'">'+(isPlaying?'&#9654;':'<i></i><i></i>')+'</span><span class="head-title">'+escapeText(title)+'</span><span class="head-local">LOCAL</span>';
  const b=$('screenBody');
  if(p.name==='now'){
    b.innerHTML=nowContent(t);progress();
    if($('scrub'))$('scrub').oninput=e=>{if(Number.isFinite(audio.duration))audio.currentTime=audio.duration*e.target.value/1000;progress();};
  }else if(p.name==='shelf'){
    b.innerHTML=collectionView(p);
    b.querySelectorAll('[data-album-offset]').forEach(el=>el.onclick=()=>{const offset=Number(el.dataset.albumOffset);offset?navigate(offset):selectItem();});
  }else{
    const entries=rowsFor(p);p.index=Math.max(0,Math.min(p.index,entries.length-1));
    b.innerHTML=entries.length?'<div class="menu-list" role="list">'+entries.map((e,i)=>'<button class="menu-row '+(i===p.index?'hi':'')+'" data-row="'+i+'"><span>'+escapeText(e.label)+'</span><small>'+escapeText(e.hint)+'</small></button>').join('')+'</div><div class="list-foot"><span>'+ (personal?'My collection':'Demo collection')+'</span><span>'+(p.index+1)+' / '+entries.length+'</span></div>':emptyView('Your collection is empty.',true);
    b.querySelectorAll('[data-row]').forEach(el=>el.onclick=()=>{p.index=Number(el.dataset.row);feedback();entries[p.index].action();});
    const sel=b.querySelector('.hi');if(sel){const list=sel.parentElement;list.scrollTop=Math.max(0,sel.offsetTop-list.offsetTop-list.clientHeight+sel.offsetHeight);}
  }
  b.querySelectorAll('[data-import]').forEach(el=>el.onclick=()=>$('files').click());
}
function renderDesk(){
  const tracks=library(), groups=albumGroups(),t=track();
  $('collectionTitle').textContent=personal?'My collection':'Demo collection';
  $('changeLibrary').textContent=personal?'Demo collection':'My collection';
  $('summary').textContent=tracks.length+' '+(tracks.length===1?'track':'tracks')+' · '+groups.length+' '+(groups.length===1?'album':'albums')+' · '+(personal?'On this device':'Original listening samples');
  $('covers').innerHTML=groups.slice(0,6).map((a,i)=>'<button class="album-card" data-desk-album="'+i+'"><img alt="" src="'+a.image+'"><span>'+escapeText(a.title)+'</span><small>'+escapeText(a.artist)+'</small></button>').join('');
  $('covers').querySelectorAll('button').forEach(el=>el.onclick=()=>{mobileView('player');stack=[{name:'home',index:1},{name:'shelf',index:Number(el.dataset.deskAlbum)}];renderScreen();});
  $('deskTracks').innerHTML=tracks.map((v,i)=>'<button class="desk-track '+(t===v?'selected':'')+'" data-t="'+i+'"><span>'+(t===v&&!audio.paused?'▶':String(i+1).padStart(2,'0'))+'</span><span><strong>'+escapeText(v.title)+'</strong><small>'+escapeText(v.artist)+'</small></span><span class="codec">'+escapeText(v.format)+'</span></button>').join('');
  $('deskTracks').querySelectorAll('button').forEach(el=>el.onclick=()=>playTrack(tracks[Number(el.dataset.t)],true));
}
function mobileView(view){
  document.body.dataset.mobile=view;
  $('playerTab').setAttribute('aria-pressed',String(view==='player'));
  $('libraryTab').setAttribute('aria-pressed',String(view==='library'));
  window.scrollTo(0,0);
}
$('playerTab').onclick=()=>mobileView('player');
$('libraryTab').onclick=()=>mobileView('library');
function render(){applySkin();renderScreen();renderDesk();}
function mountTrack(t){
  token++;audio.pause();audio.removeAttribute('src');audio.load();
  if(playingBlobUrl){URL.revokeObjectURL(playingBlobUrl);playingBlobUrl=null;}
  selectedId=t?.id||null;
  if(t){if(t.blob)playingBlobUrl=URL.createObjectURL(t.blob);audio.src=t.url||playingBlobUrl;}
}
async function startAudio(){
  const currentToken=token;
  try{await audio.play();}
  catch(e){if(currentToken===token && e.name!=='AbortError')setNotice('This browser could not play this file. Try a supported version of the recording.');}
}
function playTrack(t,start){
  if(!t)return;
  mobileView('player');
  if(t.id!==selectedId||!audio.getAttribute('src'))mountTrack(t);
  if(topPage().name!=='now')push('now');seekMode=false;
  if(start)startAudio();render();
}
function togglePlay(){feedback();const t=track()||library()[0];if(!t){push('import');return;}if(!audio.getAttribute('src'))mountTrack(t);if(audio.paused)startAudio();else audio.pause();renderScreen();}
function skip(delta,forced=false){
  const songs=library(),t=track();if(!songs.length)return;
  if(delta<0 && audio.currentTime>3 && !forced){audio.currentTime=0;progress();return;}
  const i=(songs.indexOf(t)+delta+songs.length)%songs.length, start=!audio.paused||forced;
  mountTrack(songs[i]);if(start)startAudio();render();
}
function navigate(delta){
  const p=topPage();if(!delta)return;
  const before=p.index;
  if(p.name==='now'){
    if(!seekMode)seekMode=true;
    if(Number.isFinite(audio.duration))audio.currentTime=Math.max(0,Math.min(audio.duration,audio.currentTime+delta*2));
  }else if(p.name==='shelf'){const len=albumGroups().length;if(len)p.index=((p.index+delta)%len+len)%len;}
  else{const n=rowsFor(p).length;p.index=Math.max(0,Math.min(n-1,p.index+delta));}
  if(p.name==="now" || before!==p.index)feedback();
  renderScreen();
}
function selectItem(){
  feedback("press");const p=topPage();
  if(p.name==='now'){if(!track()){push('import');return;}seekMode=!seekMode;renderScreen();}
  else if(p.name==='shelf'){const a=albumGroups()[p.index];a?push('album',a.key):push('import');}
  else rowsFor(p)[p.index]?.action();
}
function switchLibrary(toPersonal){
  personal=toPersonal;mountTrack(library()[0]);stack=[{name:'home',index:0}];seekMode=false;setNotice('');render();
}
function sideKey(delta){if(topPage().name==='now'){feedback();skip(delta);}else navigate(delta);}
$('menu').onclick=back;$('prev').onclick=()=>sideKey(-1);$('next').onclick=()=>sideKey(1);$('play').onclick=togglePlay;$('select').onclick=selectItem;
let drag=null,swallowClick=false;
function setCenterPressed(down){
  const el=$('select');if(!el)return;
  if(down){el.style.backgroundColor='#9e79d83b';el.style.boxShadow='inset 0 2px 7px #1a0c3080';}
  else if(drag){el.style.backgroundColor='transparent';el.style.boxShadow='none';}
  else{el.style.backgroundColor='';el.style.boxShadow='';}
}
function trackAngle(angle){
  if(!drag||!drag.ring)return;
  let diff=angle-drag.last;
  if(diff>Math.PI)diff-=2*Math.PI;if(diff<-Math.PI)diff+=2*Math.PI;
  drag.last=angle;drag.remainder+=diff;drag.distance+=Math.abs(diff);
  if(drag.distance>.15)drag.moved=true;
  const ratio=drag.remainder/(Math.PI/12), nearest=Math.round(ratio);
  const steps=Math.abs(ratio-nearest)<1e-9?nearest:Math.trunc(ratio);
  if(steps){drag.remainder-=steps*(Math.PI/12);navigate(steps);}
}
$('wheel').addEventListener('pointerdown',e=>{
  if(e.button!==0)return;
  const r=$('wheel').getBoundingClientRect(),x=e.clientX-r.left-r.width/2,y=e.clientY-r.top-r.height/2;
  const inside=Math.hypot(x,y)<r.width*.18;
  drag={id:e.pointerId,cx:r.left+r.width/2,cy:r.top+r.height/2,limit:r.width*.18,last:Math.atan2(y,x),remainder:0,moved:false,distance:0,ring:!inside};
  setCenterPressed(inside);
});
window.addEventListener('pointermove',e=>{
  if(!drag||drag.id!==e.pointerId)return;
  const x=e.clientX-drag.cx,y=e.clientY-drag.cy,angle=Math.atan2(y,x),inside=Math.hypot(x,y)<drag.limit;
  if(!drag.ring){
    if(inside){setCenterPressed(true);return;}
    drag.ring=true;drag.moved=true;drag.last=angle;drag.remainder=0;drag.distance=0;
    setCenterPressed(false);
    return;
  }
  trackAngle(angle);
  setCenterPressed(false);
});
function endDrag(e){
  if(!drag||drag.id!==e.pointerId)return;
  if(e.type!=='pointercancel'&&drag.ring)trackAngle(Math.atan2(e.clientY-drag.cy,e.clientX-drag.cx));
  const moved=drag.moved;drag=null;setCenterPressed(false);
  if(moved)swallowClick=true;
}
window.addEventListener('pointerdown',()=>{swallowClick=false;},true);
window.addEventListener('pointerup',endDrag);window.addEventListener('pointercancel',endDrag);
$('wheel').addEventListener('click',e=>{
  if(!swallowClick)return;
  swallowClick=false;
  e.preventDefault();
  e.stopImmediatePropagation();
},true);
$('wheel').addEventListener('wheel',e=>{e.preventDefault();navigate(Math.sign(e.deltaY));},{passive:false});
window.addEventListener('keydown',e=>{
  if($('help').open || e.ctrlKey||e.metaKey||e.altKey||e.target.matches('input,textarea,select'))return;
  const op={ArrowUp:()=>navigate(-1),ArrowDown:()=>navigate(1),ArrowLeft:()=>sideKey(-1),ArrowRight:()=>sideKey(1),Escape:back,Enter:selectItem,' ':togglePlay}[e.key];
  if((e.key==='Enter'||e.key===' ') && e.target.matches('button'))return;
  if(op){e.preventDefault();op();}
});
audio.addEventListener('play',()=>window.webkit?.messageHandlers?.["1Pod"]?.postMessage('audio'));
audio.addEventListener('timeupdate',progress);audio.addEventListener('loadedmetadata',progress);
for(const ev of ['play','pause'])audio.addEventListener(ev,()=>{renderScreen();renderDesk();});
audio.addEventListener('ended',()=>{if(library().indexOf(track())<library().length-1)skip(1,true);else render();});
audio.addEventListener('error',()=>{if(audio.getAttribute('src'))setNotice('Playback failed for this file. The original remains in your collection.');});
function openDatabase(){
  return new Promise((resolve,reject)=>{
    let r;try{r=indexedDB.open('newp3-files',1);}catch(e){reject(e);return;}
    r.onupgradeneeded=()=>r.result.createObjectStore('tracks',{keyPath:'id'});
    r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);r.onblocked=()=>reject(new Error('Storage unavailable'));
  });
}
function records(){return new Promise((resolve,reject)=>{const r=db.transaction('tracks').objectStore('tracks').getAll();r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});}
function storeRecord(row){return new Promise((resolve,reject)=>{const tx=db.transaction('tracks','readwrite');tx.objectStore('tracks').put(row);tx.oncomplete=resolve;tx.onerror=()=>reject(tx.error);tx.onabort=()=>reject(tx.error);});}
function hydrate(row){return {...row,art:row.image?URL.createObjectURL(row.image):ASSETS.fallback};}
async function importFiles(fileList){
  const candidates=Array.from(fileList), supported=/\.(mp3|flac|mp4a|m4a|aac|wav|aif|aiff|ogg|opus|alac)$/i;
  let added=0,skipped=0,dupes=0,temporary=0;const firstBefore=mine.length;
  for(const f of candidates){
    if(!supported.test(f.name)&&!f.type.startsWith('audio/')){skipped++;continue;}
    const path=f.libraryPath||f.webkitRelativePath||f.name, id=[path,f.size,f.lastModified].join('\u001f');
    if(mine.some(t=>t.id===id)){dupes++;continue;}
    let tags={};try{tags=await readTags(f);}catch{}
    const folder=path.includes('/')?path.slice(0,path.lastIndexOf('/')):'Loose files';
    const row={id,blob:/\.(mp4a|m4a)$/i.test(f.name)?f.slice(0,f.size,'audio/mp4'):f,title:tags.title||f.name.replace(/\.[^./]+$/,''),artist:tags.artist||'Unknown artist',album:tags.album||(folder==='Loose files'?'Loose files':folder.split('/').pop()),albumArtist:tags.albumartist||null,discNumber:parseInt(tags.discnumber)||1,trackNumber:parseInt(tags.tracknumber)||0,folder,format:(f.name.split('.').pop()||'audio').toUpperCase(),image:tags.image,addedAt:Date.now()};
    if(db){try{await storeRecord(row);}catch{temporary++;}}else temporary++;
    mine.push(hydrate(row));added++;
  }
  if(added||dupes){if(!personal)switchLibrary(true);if(!track())mountTrack(mine[firstBefore]||mine[0]);stack=[{name:'home',index:3},{name:'tracks',index:0}];}
  setNotice([added?added+' added':'',dupes?dupes+' already in your collection':'',skipped?skipped+' non-audio skipped':'',temporary?temporary+' available for this session only':''].filter(Boolean).join(' · ')||'No audio files selected.');render();
}
function queueImport(e){
  const list=Array.from(e.target.files);e.target.value='';if(!list.length)return;
  setNotice('Reading audio files…');
  importQueue=importQueue.then(()=>importFiles(list)).catch(()=>setNotice('Import stopped. Files already added are available in the collection.'));
}
function pickFolder(){if(window.webkit?.messageHandlers?.['1Pod']){window.webkit.messageHandlers['1Pod'].postMessage('folder');return;}if('webkitdirectory' in $('folders'))$('folders').click();else{setNotice('Choose individual audio files in this browser.');$('files').click();}}
$('addFiles').onclick=()=>$('files').click();$('addFolder').onclick=pickFolder;$('files').onchange=queueImport;$('folders').onchange=queueImport;
$('finish').onclick=()=>cycle('theme',themes);$('controls').onclick=()=>$('help').showModal();$('closeHelp').onclick=()=>$('help').close();
$('changeLibrary').onclick=()=>switchLibrary(!personal);
async function init(){
  try{db=await openDatabase();const saved=await records();saved.sort((a,b)=>a.addedAt-b.addedAt);mine.push(...saved.map(hydrate));}catch{db=null;}
  personal=mine.length>0;mountTrack(library()[0]);render();
}
init();

let providerChunks=[];
window.providerImport={
  begin(){providerChunks=[];},
  append(data){providerChunks.push(Uint8Array.from(atob(data),c=>c.charCodeAt(0)));},
  async finish(path,modified){
    const f=new File(providerChunks,[path.split('/').pop()].join(''),{lastModified:modified});
    providerChunks=[];f.libraryPath=path;
    importQueue=importQueue.catch(()=>{}).then(()=>importFiles([f]));
    await importQueue;
    return $('notice').textContent;
  },
  status(message){providerChunks=[];setNotice(message);}
};
