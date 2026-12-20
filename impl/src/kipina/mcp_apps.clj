(ns kipina.mcp-apps
  (:require [clojure.string :as str]))

(def ^:private csp-header
  "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;")

(def ^:private app-catalog
  [{:resourceUri "ui://diagram/main"
    :modality "diagram"
    :title "Kipinä Diagram"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://slides/main"
    :modality "slides"
    :title "Kipinä Slides"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://canvas/main"
    :modality "canvas"
    :title "Kipinä Editable Canvas"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://audio-transform/main"
    :modality "audio_transform"
    :title "Kipinä Audio Transform"
    :mimeType "text/html;profile=mcp-app"}])

(def ^:private app-by-uri
  (into {} (map (fn [entry] [(:resourceUri entry) entry]) app-catalog)))

(def ^:private shared-styles
  (str ":root{--bg:#080B0E;--surface:#10151A;--raised:#151B20;--border:#283038;"
       "--strong:#46535D;--text:#E7EDF2;--muted:#9BA8B2;--accent:#56E39F;"
       "--accent-strong:#2DBD78;--accent-text:#06120C;--danger:#FF6B78;}"
       ":root[data-theme='light']{--bg:#F7F9FA;--surface:#FFFFFF;--raised:#EEF2F4;"
       "--border:#C9D3D9;--strong:#82919B;--text:#142027;--muted:#52636E;"
       "--accent:#087F4D;--accent-strong:#05683E;--accent-text:#FFFFFF;--danger:#C42D43;}"
       "*{box-sizing:border-box}html,body{margin:0;padding:0;background:var(--surface);"
       "color:var(--text);font:13px/1.5 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;}"
       ".shell{padding:14px;display:flex;flex-direction:column;gap:12px;}"
       ".bar{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;"
       "padding-bottom:8px;border-bottom:1px solid var(--border);}"
       ".eyebrow{font-size:10px;letter-spacing:.12em;text-transform:uppercase;color:var(--accent);font-weight:700;}"
       ".title{margin:2px 0 0;font-size:15px;font-weight:600;}"
       ".meta{font-size:11px;color:var(--muted);}"
       ".row{display:flex;align-items:center;gap:8px;flex-wrap:wrap;}"
       "button{cursor:pointer;font:inherit;font-size:12px;padding:6px 11px;border-radius:7px;"
       "border:1px solid var(--border);background:var(--raised);color:var(--text);}"
       "button:hover{border-color:var(--strong);}"
       "button.primary{background:var(--accent-strong);border-color:var(--accent-strong);"
       "color:var(--accent-text);font-weight:600;}"
       "button:disabled{opacity:.45;cursor:not-allowed;}"
       "textarea,input{width:100%;font:inherit;font-size:12.5px;padding:8px 10px;border-radius:7px;"
       "border:1px solid var(--border);background:var(--bg);color:var(--text);}"
       ".box{border:1px solid var(--border);border-radius:9px;background:var(--bg);padding:12px;}"
       ".slide{min-height:150px;display:flex;flex-direction:column;justify-content:center;gap:8px;}"
       ".dot{width:8px;height:8px;border-radius:50%;background:var(--border);display:inline-block;}"
       ".dot.on{background:var(--accent);}"
       ".status{font-size:11.5px;color:var(--muted);min-height:16px;}"
       ".status.ok{color:var(--accent);}.status.err{color:var(--danger);}"
       ".svg-wrap{width:100%;overflow-x:auto;}"
       ".card-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:8px;}"))

(def ^:private shared-rpc-js
  (str "const state={artifact:null,slide:0,nextId:2,pending:new Map(),modality:''};"
       "const statusEl=()=>document.getElementById('status');"
       "function setStatus(m,k){const e=statusEl();if(!e)return;e.textContent=m||'';"
       "e.className='status'+(k?' '+k:'');}"
       "function post(msg){window.parent.postMessage(Object.assign({jsonrpc:'2.0'},msg),'*');}"
       "function emitSize(){const h=Math.max(260,Math.ceil(document.body.scrollHeight)+12);"
       "post({method:'ui/notifications/size-changed',params:{height:h,width:document.body.scrollWidth}});}"
       "function callTool(name,args){const id=state.nextId++;"
       "return new Promise((res,rej)=>{state.pending.set(id,{res,rej});"
       "post({id,method:'tools/call',params:{name,arguments:args}});});}"
       "function applyTheme(t){document.documentElement.dataset.theme=t==='light'?'light':'dark';}"
       "function esc(s){const d=document.createElement('span');d.textContent=s==null?'':String(s);return d.innerHTML;}"
       "function linesOf(txt){return String(txt||'').split(/\\n+/).map(s=>s.trim()).filter(Boolean);}"
       "function stepsOf(txt){const raw=String(txt||'').replace(/\\r/g,'').trim();"
       "const parts=raw.includes('->')?raw.split(/\\s*->\\s*/):linesOf(raw);"
       "return parts.map(s=>s.trim()).filter(Boolean);}"
       "function slidesOf(txt){const raw=String(txt||'').trim();"
       "if(!raw)return['No slide content'];"
       "const p=raw.includes('---')?raw.split(/\\n?---\\n?/):raw.split(/\\n{2,}/);"
       "return p.map(s=>s.trim()).filter(Boolean);}"
       "function promoteCurrent(){const a=state.artifact;if(!a)return;"
       "const summary=String(a.content||'').slice(0,220);"
       "setStatus('Promoting insight...','');"
       "callTool('promoteCanvasInsight',{canvasId:a.canvasId||a.id,title:(a.title||'Canvas insight')+' insight',summary})"
       ".then(()=>setStatus('Insight captured as proposed note.','ok'))"
       ".catch(e=>setStatus(e.message||'Promote refused.','err'));}"
       "function saveCurrent(text,note){const a=state.artifact;if(!a)return;"
       "setStatus('Saving revision...','');"
       "callTool('saveCanvasEdit',{canvasId:a.canvasId||a.id,content:text,summary:note||'Edited in MCP App'})"
       ".then(r=>{const sc=r&&r.structuredContent;if(sc){state.artifact=Object.assign({},a,sc);"
       "render();setStatus('Saved version '+sc.version+'.','ok');emitSize();}})"
       ".catch(e=>setStatus(e.message||'Save refused.','err'));}"
       "window.addEventListener('message',ev=>{if(ev.source!==window.parent)return;"
       "const m=ev.data;if(!m||m.jsonrpc!=='2.0')return;"
       "if(m.id!==undefined&&state.pending.has(m.id)){const p=state.pending.get(m.id);state.pending.delete(m.id);"
       "if(m.error)p.rej(new Error(m.error.message||'Tool call failed'));else p.res(m.result);return;}"
       "if(m.id===1&&m.result){applyTheme((m.result.hostContext||{}).theme);"
       "post({method:'ui/notifications/initialized',params:{}});emitSize();return;}"
       "if(m.method==='ui/notifications/host-context-changed'){applyTheme((m.params||{}).theme);return;}"
       "if(m.method==='ui/notifications/tool-result'){const p=m.params||{};"
       "state.artifact=p.structuredContent||{content:((p.content||[])[0]||{}).text||''};"
       "state.slide=0;render();emitSize();}});"))

(def ^:private diagram-js
  (str "function renderDiagram(host,a){const steps=stepsOf(a.content);"
       "const w=156,gap=36,h=52,total=Math.max(220,steps.length*(w+gap)-gap+24);"
       "const nodes=steps.map((s,i)=>{const x=12+i*(w+gap);"
       "const lbl=esc(s.length>18?s.slice(0,17)+'…':s);"
       "const arrow=i<steps.length-1?'<line x1=\"'+(x+w)+'\" y1=\"38\" x2=\"'+(x+w+gap-6)+'\" y2=\"38\" "
       "stroke=\"var(--accent)\" stroke-width=\"2\" marker-end=\"url(#arr)\"/>':'';"
       "return '<rect x=\"'+x+'\" y=\"12\" width=\"'+w+'\" height=\"'+h+'\" rx=\"8\" "
       "fill=\"var(--raised)\" stroke=\"var(--strong)\"/>'+"
       "'<text x=\"'+(x+w/2)+'\" y=\"42\" text-anchor=\"middle\" fill=\"var(--text)\" font-size=\"11.5\">'+lbl+'</text>'+arrow;}).join('');"
       "host.innerHTML='<div class=\"box svg-wrap\"><svg width=\"'+total+'\" height=\"78\" viewBox=\"0 0 '+total+' 78\">"
       "<defs><marker id=\"arr\" markerWidth=\"8\" markerHeight=\"8\" refX=\"6\" refY=\"4\" orient=\"auto\">"
       "<path d=\"M0,0 L8,4 L0,8 Z\" fill=\"var(--accent)\"/></marker></defs>'+nodes+'</svg></div>'"
       "+'<div class=\"box\" style=\"white-space:pre-wrap\">'+esc(a.content||'')+'</div>';}"))

(def ^:private slides-js
  (str "function renderSlides(host,a){const list=slidesOf(a.content);"
       "state.slide=Math.max(0,Math.min(list.length-1,state.slide));"
       "const dots=list.map((_,i)=>'<span class=\"dot'+(i===state.slide?' on':'')+'\"></span>').join('');"
       "host.innerHTML='<div class=\"box slide\"><div class=\"eyebrow\">Slide '+(state.slide+1)+' / '+list.length+'</div>"
       "<div style=\"font-size:14px;white-space:pre-wrap\">'+esc(list[state.slide])+'</div></div>"
       "<div class=\"row\" style=\"justify-content:space-between\">"
       "<div class=\"row\"><button id=\"prevS\">Prev</button><button id=\"nextS\">Next</button></div>"
       "<div class=\"row\">'+dots+'</div></div>';"
       "const prev=document.getElementById('prevS'),next=document.getElementById('nextS');"
       "prev.disabled=state.slide===0;next.disabled=state.slide===list.length-1;"
       "prev.onclick=()=>{state.slide--;render();emitSize();};"
       "next.onclick=()=>{state.slide++;render();emitSize();};}"))

(def ^:private canvas-editor-js
  (str "function renderEditor(host,a){host.innerHTML='<textarea id=\"edText\" rows=\"6\"></textarea>"
       "<div class=\"row\"><input id=\"edNote\" placeholder=\"Edit summary note\" style=\"flex:1;min-width:140px\">"
       "<button class=\"primary\" id=\"edSave\">Save edit</button></div>';"
       "const ta=document.getElementById('edText');ta.value=a.content||'';"
       "document.getElementById('edSave').onclick=()=>saveCurrent(ta.value,document.getElementById('edNote').value);}"))

(def ^:private audio-js
  (str "function renderAudio(host,a){const parts=linesOf(a.content);"
       "const bars=Array.from({length:28},(_,i)=>{const bh=10+((i*13+String(a.content||'').length)%28);"
       "return '<rect x=\"'+(i*10)+'\" y=\"'+(40-bh)/2+'\" width=\"5\" height=\"'+bh+'\" rx=\"2\" fill=\"var(--accent)\"/>';}).join('');"
       "const cards=(parts.length?parts:['Audio transform ready']).map((t,i)=>"
       "'<div class=\"box\"><div class=\"eyebrow\">Segment '+(i+1)+'</div><div>'+esc(t)+'</div></div>').join('');"
       "host.innerHTML='<div class=\"box svg-wrap\"><svg width=\"285\" height=\"42\" viewBox=\"0 0 285 42\">'+bars+'</svg></div>"
       "<div class=\"card-grid\">'+cards+'</div>';}"))

(defn- renderer-js [modality]
  (case modality
    "diagram"         (str diagram-js "function renderView(h,a){renderDiagram(h,a);}")
    "slides"          (str slides-js "function renderView(h,a){renderSlides(h,a);}")
    "canvas"          (str canvas-editor-js "function renderView(h,a){renderEditor(h,a);}")
    "audio_transform" (str audio-js "function renderView(h,a){renderAudio(h,a);}")))

(defn- app-html [{:keys [modality title resourceUri]}]
  (str "<!doctype html><html lang='en' data-theme='dark'><head><meta charset='utf-8'>"
       "<meta name='viewport' content='width=device-width,initial-scale=1'>"
       "<title>" title "</title><style>" shared-styles "</style></head><body>"
       "<div class='shell'><div class='bar'><div><div class='eyebrow'>" modality " · " resourceUri "</div>"
       "<h2 class='title' id='appTitle'>" title "</h2></div>"
       "<div class='row'><span class='meta' id='verMeta'>v1</span>"
       "<button id='promoteBtn'>Promote insight</button></div></div>"
       "<div id='viewHost'></div><div id='status' class='status'>Waiting for host handshake...</div></div>"
       "<script>" shared-rpc-js (renderer-js modality)
       "function render(){const a=state.artifact;if(!a)return;"
       "document.getElementById('appTitle').textContent=a.title||'" title "';"
       "document.getElementById('verMeta').textContent='v'+(a.version||1);"
       "renderView(document.getElementById('viewHost'),a);"
       "document.getElementById('promoteBtn').onclick=promoteCurrent;"
       "setStatus('Connected ('+String(a.modality||'" modality "')+')','ok');}"
       "post({id:1,method:'ui/initialize',params:{protocolVersion:'2025-11-21',"
       "appInfo:{name:'" title "',version:'1.0.0'},appCapabilities:{tools:{listChanged:false}}}});"
       "</script></body></html>"))

(defn list-apps []
  {:status 200
   :body {:apps app-catalog}})

(defn- query-uri-param [request]
  (or (get-in request [:query-params "uri"])
      (get-in request [:query-params :uri])
      (some (fn [part]
              (let [[k v] (str/split part #"=" 2)]
                (when (= "uri" k)
                  (java.net.URLDecoder/decode (or v "") "UTF-8"))))
            (str/split (or (:query-string request) "") #"&"))))

(defn resource [request]
  (let [uri (str/trim (str (or (query-uri-param request) "")))]
    (cond
      (not (str/starts-with? uri "ui://"))
      {:status 400
       :headers {"Content-Type" "application/json"}
       :body {:error "Provide a valid ui:// MCP App resource URI; inspect GET /api/mcp-apps for available URIs."}}
      (not (contains? app-by-uri uri))
      {:status 404
       :headers {"Content-Type" "application/json"}
       :body {:error (str "MCP App resource " uri " was not found. Inspect GET /api/mcp-apps for available URIs.")}}
      :else
      {:status 200
       :headers {"Content-Type" "text/html; charset=utf-8"
                 "Cache-Control" "no-store"
                 "Content-Security-Policy" csp-header}
       :body (app-html (get app-by-uri uri))})))
