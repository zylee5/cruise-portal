(function(){var m=location.hash.match(/^#hl=(.+)$/);if(!m)return;var spec=decodeURIComponent(m[1]);
var st=document.createElement('style');st.textContent='.hl-ring{outline:3px solid #D9583B!important;outline-offset:4px!important;box-shadow:0 0 0 10px rgb(217 88 59 / .18)!important;position:relative;z-index:60}';document.head.appendChild(st);
function find(){if(spec.indexOf('sel:')===0)return document.querySelector(spec.slice(4));var p=spec.split('~'),t=p[0],n=+(p[1]||0);
var els=[].slice.call(document.querySelectorAll('button,a,label,input,textarea'));var ex=els.filter(function(e){return (e.textContent||'').replace(/\s+/g,' ').trim()===t});
if(!ex.length)ex=els.filter(function(e){return (e.textContent||'').replace(/\s+/g,' ').trim().indexOf(t)===0});return ex[n]||null;}
var e=find();if(!e)return;e.classList.add('hl-ring');var r=e.getBoundingClientRect();window.scrollTo(0,Math.max(0,r.top+window.scrollY-innerHeight*0.42));
document.querySelectorAll('.scroll').forEach(function(s){if(s.contains(e)){s.scrollTop=Math.max(0,e.offsetTop-260);}});})();