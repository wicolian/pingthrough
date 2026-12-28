// A push arrives empty, because Apple or Google carry it. This worker gets the text from your own server.
// Its scope is /y/ and holds no secret: the push service sees the scope. The page leaves the link in this cache.
const store = () => caches.open("pingthrough"), text = async key => (await (await store()).match(key))?.text()
const within = seconds => ({ cache: "no-store", signal: AbortSignal.timeout(seconds * 1000) })

addEventListener("install", () => skipWaiting())
addEventListener("activate", e => e.waitUntil(clients.claim()))

let turn = Promise.resolve()                    // two pushes at once must not show the same question twice
addEventListener("push", e => e.waitUntil(turn = turn.catch(() => {}).then(show)))    // one that failed must not stop the next

async function show() {
  let title = "Pingthrough", body = "Open to see it.", tag = "pingthrough", silent = false
  try {
    const shown = JSON.parse(await text("/y/shown") || "[]")
    const now = await (await fetch(`/p/${await text("/y/link")}/now`, within(6))).json()
    const all = [...now.questions, ...now.recent.filter(r => !r.answer)]
    const next = all.find(q => !shown.includes(q.id)) || (!now.notification && now.questions.at(-1))
    if (next) {
      title = next.answer === undefined ? `${next.from} asks` : `${next.from} says`; body = next.text; tag = next.id
      await (await store()).put("/y/shown", new Response(JSON.stringify([next.id, ...shown].slice(0, 40))))
    } else if (now.notification) {
      // Publishers control only the body. They never supply an agent name, title or approval buttons.
      title = "Pingthrough notification"
      body = now.notification.message
      tag = "message-" + now.notification.id
      silent = now.notification.silent
    } else body = "The question has ended."
  } catch {}                                    // no connection to the server: still show something, or iOS stops the pushes
  await registration.showNotification(title, { body, tag, silent, renotify: true, icon: "/y/icon-180.png" })
}

addEventListener("notificationclick", e => {
  e.notification.close()
  e.waitUntil((async () => {
    const page = `/y/${await text("/y/link")}/`, open = await clients.matchAll({ type: "window", includeUncontrolled: true })
    const here = open.find(c => new URL(c.url).pathname === page)
    if (!here) return clients.openWindow(page)
    here.postMessage("look"); return here.focus()
  })())
})

// Keep the last page, so that it can say what is wrong when the server cannot be reached.
addEventListener("fetch", e => { if (e.request.mode === "navigate") e.respondWith(page(e.request)) })
async function page(request) {
  try {
    const r = await fetch(request.url, within(6))
    if (r.ok) await (await store()).put("/y/page", r.clone())
    return r
  } catch { return await (await store()).match("/y/page") || Response.error() }
}
