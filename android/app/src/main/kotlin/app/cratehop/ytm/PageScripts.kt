package app.cratehop.ytm

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What runs inside music.youtube.com. Answers go through a message channel that exists only on that origin, so neither side polls or uses
 * page timers. A script returns at once: "ok" = it went ahead, "no <reason>" = it certainly sent nothing.
 * test/ytm/page-scripts.test.js reads the raw strings from this file, so keep them free of Kotlin templates.
 */
internal object PageScripts {
    /** a: {bridge, id, origin, ...}. BODY is replaced. No global of ours is left on the page. */
    private const val FRAME = """(a=>{
  const bridge=window[a.bridge]
  if(window.top!==window||location.origin!==a.origin||!bridge)return 'no page'
  const say=(kind,text)=>bridge.postMessage(a.id+' '+kind+'\n'+text)
  const get=k=>{const y=window.ytcfg;return y?(typeof y.get==='function'?y.get(k):y.data_&&y.data_[k]):undefined}
  const who=()=>JSON.stringify([get('DATASYNC_ID'),get('DELEGATED_SESSION_ID'),get('SESSION_INDEX'),get('LOGGED_IN')].map(v=>v==null?null:v))
  if(!get('INNERTUBE_CONTEXT'))return 'no config'
  BODY
  return 'ok'
})"""

    const val PROBE = """say('done','')"""

    /** Needs CLIENT. */
    const val CONFIG = """say('done',JSON.stringify({who:who(),config:YTM.readPageConfig(window)}))"""

    /** Needs CLIENT. The one-shot call(), not account(), because that one retries with page timers. */
    const val ACCOUNT = """
  const c=YTM.readPageConfig(window),premium=get('IS_SUBSCRIBER')
  const has=(n,k)=>!!n&&typeof n==='object'&&(k in n||Object.values(n).some(v=>has(v,k)))
  YTM.fromPage(window).call('account/account_menu',{}).then(d=>{
    const p=YTM.parseAccount(d)
    say('done',JSON.stringify({who:who(),config:c,name:p.name,handle:p.handle,email:p.email,premium:typeof premium==='boolean'?premium:null,noChannel:!p.handle&&has(d,'channelCreationFormEndpoint')}))
  }).catch(e=>say('fail',String(e&&e.kind||'bad-shape')))"""

    /**
     * a: {path, headers, body, who, until}. Everything before fetch() is synchronous, so a "no" is certain. `until` stops a script that was stuck in a
     * frozen page from sending long after the app gave up on it, when the same songs may have been added another way.
     */
    const val FETCH = """
  if(Date.now()>a.until)return 'no late'
  if(who()!==a.who)return 'no account'
  const t0=Date.now();let t1=t0
  window.fetch(a.path,{method:'POST',credentials:'include',redirect:'error',headers:a.headers,body:a.body}).then(r=>{
    t1=Date.now();const headers={};r.headers.forEach((v,k)=>{headers[k]=v})
    return r.text().then(s=>{
      const cuts=[0]
      while(cuts[cuts.length-1]<s.length){let e=Math.min(cuts[cuts.length-1]+a.chunk,s.length);const c=s.charCodeAt(e-1);if(e<s.length&&c>=0xD800&&c<0xDC00)e++;cuts.push(e)}
      say('head',JSON.stringify({status:r.status,headers,length:s.length,t0,t1,t2:Date.now()}))
      for(let i=1;i<cuts.length;i++)say('part',s.slice(cuts[i-1],cuts[i]))
      say('end','')
    })
  }).catch(()=>say('fail','lost'))"""

    /** For the player only. YouTube may open a song as its twin (song or music video), so the first thing that plays counts as the song.
     *  Tells the app once: "media" when there is something to hear (an ad counts), "cannot" when YouTube says that this video does not play. */
    const val PLAYER = """((id,bridge)=>{
  const mark=Symbol.for('player-guard');if(window.top!==window||window[mark])return;window[mark]=true
  let twin=null,heard=false,over=false,told=false,touched=0
  const tell=s=>{if(told)return;told=true;clearInterval(watch);const b=window[bridge];if(b)b.postMessage(s)}
  const box=()=>document.getElementById('movie_player')
  const current=()=>{let v;try{v=box().getVideoData().video_id}catch(e){}return v||new URL(location.href).searchParams.get('v')}
  const watch=setInterval(()=>{let s;try{s=box().getPlayerResponse().playabilityStatus.status}catch(e){}if(s&&s!=='OK'&&s!=='LIVE_STREAM_OFFLINE')tell('cannot')},500)
  const look=e=>{
    const m=e.target;if(!(m instanceof HTMLMediaElement))return
    if(e.type!=='ended')tell('media')
    if((box()&&box().classList.contains('ad-showing')))return
    if(e.type==='ended'){over=true;return}
    const now=current()
    if(now===id||(now&&now===twin)){heard=heard||now===id;return}
    if(now&&!over&&(!heard&&!twin||Date.now()-touched<8000)){twin=now;return}
    if(now||over)m.pause()
  }
  for(const t of ['pointerdown','keydown'])document.addEventListener(t,e=>{if(e.isTrusted){touched=Date.now();over=false}},true)
  for(const t of ['play','playing','loadeddata','timeupdate','ended'])document.addEventListener(t,look,true)
})"""

    /** Shown in place of the player. */
    fun sorry(why: String) = "<!doctype html><meta name=viewport content='width=device-width'><style>:root{color-scheme:light dark}body{margin:0;min-height:100vh;display:grid;place-items:center;background:Canvas;color:CanvasText;font:16px system-ui;text-align:center}p{margin:24px}</style><p role=alert>$why</p>"
    /** ytm.js without leaving anything on the page. */
    fun client(source: String) = "const YTM=(()=>{const module={exports:{}};$source\n;return module.exports})();"
    fun call(body: String, args: JsonObject) = FRAME.replace("BODY", body) + "(" + args + ")"
    fun player(videoId: String, bridge: String) = PLAYER + "(" + JsonPrimitive(videoId) + "," + JsonPrimitive(bridge) + ")"
}
