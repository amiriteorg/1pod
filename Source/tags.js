// Read a bounded metadata prefix. Audio playback uses the original file.
async function readTags(file) {
  const bytes = new Uint8Array(await file.slice(0, 4 * 1024 * 1024).arrayBuffer());
  const view = new DataView(bytes.buffer);
  const latin = new TextDecoder('latin1');
  const utf8 = new TextDecoder();
  const text = (a,b) => latin.decode(bytes.subarray(a,b));
  const synchsafe = i => bytes.slice(i,i+4).reduce((n,b)=>n*128+(b&127),0);
  const tags = {};
  const safeImage = (start,end,mime) => {
    if (end<=bytes.length && end>start && end-start<3e6 && /^image\/(jpeg|png|webp|gif)$/i.test(mime))
      tags.image = new Blob([bytes.slice(start,end)],{type:mime});
  };
  if(text(4,8)==='ftyp')return readM4ATags(file);
  if (text(0,4)==='fLaC') {
    let pos=4;
    while(pos+4<=bytes.length) {
      const header=bytes[pos], type=header&127, size=(bytes[pos+1]<<16)+(bytes[pos+2]<<8)+bytes[pos+3];
      const a=pos+4, end=a+size;
      if(end>bytes.length) break;
      if(type===4 && size>=8) {
        let k=a+4+view.getUint32(a,true);
        if(k+4<=end){
          const num=view.getUint32(k,true);k+=4;
          for(let n=0;n<num && k+4<=end;n++){
            const len=view.getUint32(k,true);k+=4;if(k+len>end)break;
            const row=utf8.decode(bytes.subarray(k,k+len)), eq=row.indexOf('=');
            const key=row.slice(0,eq).toLowerCase();
            if(eq>0 && ['title','artist','album','albumartist','discnumber','tracknumber'].includes(key))tags[key]=row.slice(eq+1);
            k+=len;
          }
        }
      }
      if(type===6 && size>=32){
        const mimeLength=view.getUint32(a+4);let k=a+8+mimeLength;
        if(k+4<=end){
          const mime=text(a+8,k);k+=4+view.getUint32(k);
          if(k+20<=end){k+=16;const len=view.getUint32(k);if(k+4+len<=end)safeImage(k+4,k+4+len,mime);}
        }
      }
      pos=end;if(header&128)break;
    }
  } else if(text(0,3)==='ID3' && [3,4].includes(bytes[3]) && !(bytes[5]&0xc0)) {
    const version=bytes[3],end=Math.min(bytes.length,10+synchsafe(6));
    const names={TIT2:'title',TPE1:'artist',TALB:'album',TRCK:'tracknumber',TPE2:'albumartist',TPOS:'discnumber'};
    for(let p=10;p+10<=end;){
      const id=text(p,p+4), len=version===4?synchsafe(p+4):view.getUint32(p+4);
      const a=p+10,b=a+len;
      if(!/^[A-Z0-9]{4}$/.test(id)||len<1||b>end)break;
      if(names[id]){
        const decoder=['latin1','utf-16','utf-16be','utf-8'][bytes[a]];
        if(decoder) tags[names[id]]=new TextDecoder(decoder).decode(bytes.subarray(a+1,b)).replace(/\0/g,' ').trim();
      } else if(id==='APIC'){
        let k=a+1;while(k<b && bytes[k])k++;
        const mime=text(a+1,k);k+=2;let offset=1;
        if(bytes[a]===1||bytes[a]===2){offset=2;while(k+1<b && (bytes[k]||bytes[k+1]))k+=2;}
        else{while(k<b && bytes[k])k++;}
        safeImage(k+offset,b,mime);
      }
      p=b;
    }
  }
  return tags;
}

// Walk atom headers so a trailing metadata block can be reached without loading audio samples.
async function readM4ATags(file) {
  const tags = {}, text = new TextDecoder(), names = {'©nam':'title','©ART':'artist','©alb':'album','aART':'albumartist'};
  let budget = 4096;
  async function walk(start,end,level,item) {
    for(let at=start;at+8<=end && budget-->0;){
      const buf=await file.slice(at,at+16).arrayBuffer(), view=new DataView(buf);
      const kind=String.fromCharCode(...new Uint8Array(buf,4,4));
      let length=view.getUint32(0),header=8;
      if(length===1){if(buf.byteLength<16)return;length=Number(view.getBigUint64(8));header=16;}
      if(!length)length=end-at;
      if(length<header || length>end-at)return;
      const body=at+header, limit=at+length;
      if(level<6 && ['moov','udta','meta','ilst'].includes(kind))
        await walk(body+(kind==='meta'?4:0),limit,level+1,null);
      else if(kind in names || ['covr','trkn','disk'].includes(kind))await walk(body,limit,level+1,kind);
      else if(kind==='data' && item && limit>=body+8 && length<=4*1024*1024){
        const b=new Uint8Array(await file.slice(body+8,limit).arrayBuffer());
        if(names[item])tags[names[item]]=text.decode(b).replace(/\0/g,'').trim();
        if((item==='trkn'||item==='disk') && b.length>=4)tags[item==='trkn'?'tracknumber':'discnumber']=b[2]*256+b[3];
        if(item==='covr' && (b[0]===255||b[0]===137))tags.image=new Blob([b],{type:b[0]===255?'image/jpeg':'image/png'});
      }
      at=limit;
    }
  }
  await walk(0,file.size,0,null);return tags;
}
