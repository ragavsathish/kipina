(ns kipina.voice-ui
  (:require [kipina.ui :as ui]))

(def widget-js
  "(()=>{const e=document.currentScript.parentElement;const b=document.createElement('button');b.textContent='Start voice';b.style.background='var(--color-primary)';const s=document.createElement('button');s.textContent='Stop voice';s.style.cssText='background:transparent;border:1px solid var(--color-danger)';const status=document.createElement('span');status.textContent='READY / LISTENING / THINKING / SPEAKING';const note=document.createElement('span');note.textContent='Audio stays on this machine';const files=document.createElement('div');files.textContent='Cited files';e.append(status,b,s,note,files);b.onclick=async()=>{const stream=await navigator.mediaDevices.getUserMedia({audio:true});const pc=new RTCPeerConnection();stream.getTracks().forEach(t=>pc.addTrack(t,stream));const offer=await pc.createOffer();await pc.setLocalDescription(offer);await fetch('/api/voice/offer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({type:offer.type,sdp:offer.sdp})})};})();")

(defn page []
  (ui/render-html "public/voice.html"))

(defn widget []
  widget-js)
