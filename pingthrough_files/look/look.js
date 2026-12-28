// What the three pages share: the picture of the tube, the colour of the page, and small helpers.
const $ = id => document.getElementById(id), calm = matchMedia("(prefers-reduced-motion:reduce)").matches
const night = matchMedia("(prefers-color-scheme:dark)")

function show(name) {                 // the new picture fades in over the old one
  const box = $("pic"); if (box.dataset.name === name) return; box.dataset.name = name; const grey = name === "paused"; document.body.classList.toggle("grey", grey)
  document.querySelectorAll("meta[name=theme-color]").forEach(m => m.content = /dark/.test(m.media) ? grey ? "#565f68" : "#203e74" : grey ? "#d0d7df" : "#a6d9ee")
  const p = document.createElement("picture"), s = document.createElement("source"), i = new Image()
  s.media = "(prefers-color-scheme:dark)"; s.srcset = `/look/${name}-night.webp`; i.alt = ""; i.src = `/look/${name}.webp`; p.className = "new"; p.append(s, i); box.append(p); i.onerror = () => p.remove(); clear()
  const old = [...box.children].slice(0, -1), start = () => requestAnimationFrame(() => { p.className = ""; setTimeout(() => old.forEach(e => e.remove()), 550) })
  i.decode ? i.decode().then(start, start) : start()
}

// On a phone the words never run over the capsule or the rings: the picture moves up, and goes away when the words need all the room.
const LOWEST = { out: .85, in: .8, many: .72, gate: .74 }
function clear() {
  const first = [...document.querySelectorAll("#who,#shots,#many,main h1")].find(e => e.offsetParent), box = $("pic"); if (!first) return
  const wide = innerWidth >= 820, scrolled = $("main")?.scrollTop || scrollY, lift = Math.min(0, first.getBoundingClientRect().top + scrolled - 12 - (LOWEST[box.dataset.name] || .77) * box.offsetHeight)
  box.style.transform = wide || !lift ? "" : `translateY(${Math.round(lift)}px)`; box.style.opacity = !wide && lift < -.5 * box.offsetHeight ? 0 : ""
}
const watch = new ResizeObserver(clear); document.querySelectorAll("main section").forEach(e => watch.observe(e)); addEventListener("resize", clear)
addEventListener("load", () => ["", "-night"].forEach(n => new Image().src = `/look/paused${n}.webp`))       // it is needed when the server is gone, and then it is too late to get it

let film                              // the capsule on its way through the tube. Loaded only when something may arrive
const ready = () => { if (!calm && !film) { film = new Image(); film.src = `/look/run${night.matches ? "-night" : ""}.webp` } }
async function run(last) {            // plays it once, then shows where it came out
  if (calm || !film?.complete || !film.naturalWidth) return show(last)
  const f = film; film = null; $("pic").dataset.name = "run"; document.body.classList.remove("grey"); $("pic").replaceChildren(f)
  await new Promise(r => setTimeout(r, 640)); if ($("pic").dataset.name === "run") show(last)
}

const logo = name => { const i = document.createElement("i"), known = /^(claude|github|messages)\b/i.exec(name)
  if (known) { const p = new Image(); p.src = `/look/${known[1].toLowerCase()}.png`; p.alt = ""; i.append(p) }     // the official icon, or a plain sign: never an imitation
  else i.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"><path d="M5 6h14a1.5 1.5 0 0 1 1.5 1.5v8a1.5 1.5 0 0 1-1.5 1.5h-7l-4 3.5v-3.5H5a1.5 1.5 0 0 1-1.5-1.5v-8A1.5 1.5 0 0 1 5 6z"/></svg>'
  return i }

async function copy(b, text) {        // says so on the button itself
  const at = b.querySelector("span") || b, label = at.dataset.label ||= at.textContent
  try { await navigator.clipboard.writeText(text); at.textContent = "Copied"; setTimeout(() => at.textContent = label, 1800); return true } catch { prompt("Copy this:", text) }
}

document.querySelectorAll("[data-open]").forEach(b => b.onclick = () => $(b.dataset.open).showModal())
document.querySelectorAll("dialog").forEach(d => (d.firstElementChild.tabIndex = -1, d.firstElementChild.autofocus = true, d.onclick = e => { if (e.target === d || e.target.closest("[data-close]")) d.close() }))
