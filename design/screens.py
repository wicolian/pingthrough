# Writes the six screens as one page: python3 screens.py screens.html
import base64,sys,os
b=lambda p:base64.b64encode(open(p,"rb").read()).decode()
img=lambda n:"data:image/jpeg;base64,"+b(f"pictures/{n}.jpg")
font=b("Onest.woff2")
sig='<svg width="46" height="14" viewBox="0 0 46 14" fill="currentColor"><path d="M1 12 13 1v11z"/><path d="M9 7.2a8 8 0 0 0-8.6-.1" opacity="0"/><path d="M17 5.3a10 10 0 0 1 12 0L23 12.6z"/><rect x="35" y="1.6" width="7" height="11" rx="1.6"/></svg>'
bar=f'<div class="bar"><span>9:41</span>{sig}</div>'
I=dict(
 msg='<i style="background:#2f7cf6"><svg viewBox="0 0 24 24"><path fill="#fff" d="M5 5h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-8l-4.5 3.2V17H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z"/></svg></i>',
 mail='<i style="background:#fff;box-shadow:inset 0 0 0 1px #0001"><svg viewBox="0 0 24 24"><path fill="#e34133" d="M4 6h16v12H4z"/><path d="m4 7 8 6 8-6" stroke="#fff" stroke-width="2.2" fill="none"/></svg></i>',
 lock='<i style="background:var(--soft)"><svg viewBox="0 0 24 24" fill="none" stroke="var(--ink)" stroke-width="2" stroke-linecap="round"><rect x="5" y="11" width="14" height="9" rx="2.5"/><path d="M8.5 11V8a3.5 3.5 0 0 1 7 0v3"/></svg></i>',
 gear='<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 7h9M19 7h1M4 17h1M11 17h9"/><circle cx="16" cy="7" r="2.6"/><circle cx="8" cy="17" r="2.6"/></svg>',
 copy='<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"><rect x="9" y="9" width="11" height="11" rx="2.5"/><path d="M5 15H4V6a2 2 0 0 1 2-2h9v1"/></svg>')
def row(i,t,s,r): return f'<li>{I[i]}<div><b>{t}</b><span>{s}</span></div><time>{r}</time></li>'
home=lambda: '<ul class="sheet">'+row("msg","Messages","Went through","2 min")+row("lock","Bank message","Stayed on this phone","1 h")+row("mail","Gmail","Went through","3 h")+row("msg","Messages","Went through","9 h")+'</ul>'
dots=lambda n:'<div class="dots">'+"".join(f'<s class="{"f" if k<n else ""}"></s>' for k in range(4))+'</div>'
def phone(cls,pic,body,top=""): return f'<div class="ph {cls}"><img class="pic" src="{img(pic)}">{bar}{top}<div class="body">{body}</div><div class="nav"></div></div>'
gear=f'<div class="gear">{I["gear"]}</div>'
S=[
 phone("day","empty",f'<h1>Your codes, on your server.</h1><p>Run this there, then point your camera at the QR code it shows.</p><div class="cmd">pingthrough add phone{I["copy"]}</div><a class="btn">Open camera</a><a class="txt">Paste a link instead</a>'),
 phone("day","top",f'<div class="note">{I["msg"]}<div><b>GitHub</b><span>482 913 is your sign-in code.</span></div><time>now</time></div><h1>Let new texts through.</h1><p>Only new ones. Bank, card, tax and ID messages never leave this phone.</p><a class="btn">Allow texts</a><a class="txt">Skip</a>',dots(2)),
 phone("day big","out",'<div class="code">704 159</div><h1>It got through.</h1><p>Your server <b>atlas</b> has this test code. Real ones now go the same way.</p><a class="btn">Done</a>',dots(4)),
 phone("day home","on",f'<h1>Codes are going to atlas.</h1><div class="two"><a class="btn">Pause</a><a class="btn q">Send a test</a></div>{home()}',gear),
 phone("grey home","paused",f'<h1>Paused. Nothing leaves this phone.</h1><div class="two"><a class="btn y">Turn on</a></div>{home()}',gear),
 phone("night home","night",f'<h1>Codes are going to atlas.</h1><div class="two"><a class="btn">Pause</a><a class="btn q">Send a test</a></div>{home()}',gear)]
pick=[int(x) for x in sys.argv[2].split(",")] if len(sys.argv)>2 else range(6)
css=open("screens.css").read().replace("FONT",font)
open(sys.argv[1],"w").write(f'<!doctype html><meta charset="utf-8"><style>{css}</style><div class="row">'+"".join(S[i] for i in pick)+"</div>")
