import assert from "node:assert/strict"
import { readFile } from "node:fs/promises"
import { test } from "node:test"
import { runInNewContext } from "node:vm"

test("a new notification can follow an open question without becoming an approval", async () => {
  const events = {}, messages = [], cache = new Map([["/y/link", new Response("paired")]])
  const page = { questions: [{ id: "q1", from: "Builder", text: "Continue?" }], recent: [] }
  runInNewContext(await readFile(new URL("../pingthrough_files/sw.js", import.meta.url), "utf8"), {
    addEventListener: (name, f) => { events[name] = f },
    registration: { showNotification: (title, options) => messages.push({ title, ...options }) },
    caches: { open: async () => ({ match: key => cache.get(key)?.clone(), put: (key, value) => cache.set(key, value) }) },
    fetch: async () => Response.json(page),
    AbortSignal, Response
  })
  const push = () => new Promise((resolve, reject) => events.push({ waitUntil: p => p.then(resolve, reject) }))
  await push()
  assert.equal(messages[0].title, "Builder asks")
  page.notification = { id: "m1", message: "Job completed", silent: true }
  await push()
  assert.equal(messages[1].title, "Pingthrough notification")
  assert.equal(messages[1].body, "Job completed")
  assert.equal(messages[1].silent, true)
  assert.equal(messages[1].actions, undefined)
})
