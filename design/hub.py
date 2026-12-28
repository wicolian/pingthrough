# Writes the six hub screens and the terminal as one page: python3 hub.py hub.html
import sys, random
src = open("screens.py").read().split("\nS=[")[0]          # the shared parts: font, icons, phone frame
exec(src)
random.seed(4)
def qr(n=25):
    def eye(x,y): return f'<path d="M{x} {y}h7v7h-7zM{x+1} {y+1}v5h5v-5z" fill-rule="evenodd"/><rect x="{x+2}" y="{y+2}" width="3" height="3"/>'
    bits="".join(f'<rect x="{x}" y="{y}" width="1.03" height="1.03"/>' for x in range(n) for y in range(n) if random.random()<.48 and not((x<8 and y<8)or(x>n-9 and y<8)or(x<8 and y>n-9)))
    return f'<svg viewBox="0 0 {n} {n}" fill="#0b1a2b">{eye(0,0)}{eye(n-7,0)}{eye(0,n-7)}{bits}</svg>'
ic=lambda bg,p:f'<i style="background:{bg}"><svg viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">{p}</svg></i>'
I.update(
 bot=logo('claude'), git=logo('github'), auth=logo('google-authenticator'),
 disk=ic("#16a37b",'<ellipse cx="12" cy="6.5" rx="6.5" ry="2.7"/><path d="M5.500 6.500v11c0 1.500 2.900 2.700 6.500 2.700s6.500-1.200 6.500-2.700v-11M5.500 12c0 1.500 2.900 2.700 6.500 2.700s6.500-1.200 6.500-2.700"/>'),
 door=ic("#6b5be0",'<path d="M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15zM10 20.500h4"/>'),
 shop=ic("#160503",'<circle cx="12" cy="12" r="7.500"/><path d="M4.500 12h15M12 4.500c2.300 2.200 3.200 4.700 3.200 7.500s-.9 5.300-3.200 7.500c-2.300-2.200-3.200-4.700-3.200-7.500S9.700 6.700 12 4.500z"/>'),
 back='<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.200" stroke-linecap="round" stroke-linejoin="round"><path d="M14.500 5.500 8 12l6.500 6.500"/></svg>')
who=lambda i,n,t:f'<div class="who">{I[i]}{n}<time>{t}</time></div>'
back=f'<div class="back">{I["back"]}</div>'
seg=lambda i,t,s,k,c="":f'<li>{I[i]}<div><b>{t}</b><span>{s}</span></div><span class="seg {c}">{k}</span></li>'
S=[
 phone("day home","on",'<h1>All quiet. Codes go to atlas.</h1><div class="two"><a class="btn">Pause</a><a class="btn q">Send a test</a></div><ul class="sheet">'+row("bot","Claude","Tests pass. The fix is live.","2 min")+row("git","GitHub code","Went to atlas","9 min")+row("disk","Nightly backup","Done, 41 GB","3 h")+row("door","Front door","Someone rang","5 h")+'</ul>',gear),
 phone("day ask","gate",who("bot","Claude asks","4 min left")+'<h1>Pay ₹500 to Airtel?</h1><p>The January phone bill, from your HDFC account. No answer means no.</p><div class="pair"><a class="btn q">No</a><a class="btn">Yes, pay ₹500</a></div>'),
 phone("alarm","alarm",who("shop","shop.example","since 9:38")+'<h1>Your shop is down.</h1><p>Nobody can buy right now. This rings every minute until you take it.</p><a class="btn">I have it</a><a class="txt">Quiet for an hour</a>'),
 phone("day","many",f'<div class="shots">{I["auth"]}<div>{qr()}</div><div>{qr()}</div><div>{qr()}</div></div><h1>Drop in your authenticator.</h1><p>Export in Google Authenticator, screenshot it, drop it here. The picture never leaves this phone.</p><a class="btn">Choose screenshots</a><a class="txt">Use the camera</a>'),
 phone("day big","in",'<div class="n">30</div><h1>accounts are in.</h1><p>Your agents on <b>atlas</b> can get these codes now. The 3 screenshots hold your keys, so delete them.</p><a class="btn">Delete 3 screenshots</a><a class="txt">Keep them</a>'),
 f'<div class="ph day full"><img class="pic" src="{img("peek")}">{bar}{back}<div class="body"><h1>Who may ring this phone?</h1><ul class="sheet">'+seg("shop","Shop is down","Even at night","Always","on")+seg("bot","Claude","Questions and news","Daytime")+seg("door","Front door","Someone rang","Daytime")+seg("disk","Nightly backup","Only if it fails","Silent","off")+seg("msg","Codes","They go to atlas","Silent","off")+'</ul></div><div class="nav"></div></div>']
term=f'<div class="term"><pre><u>$</u> pingthrough accounts add\nPoint your phone at this code, or drop screenshots here.\n\n<u>$</u> pingthrough accounts add <b>~/Desktop/export-1.png ~/Desktop/export-2.png</b>\nRead 2 of 3 codes. 20 accounts are in.\nOne more screenshot is missing: <b>code 3</b>.</pre><div class="qr">{qr(29)}</div></div>'
css=(open("screens.css").read()+open("hub.css").read()).replace("FONT",font)
pick=[int(x) for x in sys.argv[2].split(",")] if len(sys.argv)>2 else range(6)
open(sys.argv[1],"w").write(f'<!doctype html><meta charset="utf-8"><style>{css}</style><div class="row">'+"".join(S[i] for i in pick)+(term if len(sys.argv)<=2 else "")+"</div>")
