"use strict"
/* Runs ytm.js inside real Chromium on a local page that has a strict CSP with Trusted Types, a fake ytcfg and fake cookies.
 * Shows what such a policy does and does not block. It is NOT a test against music.youtube.com.
 * usage: PLAYWRIGHT=/path/to/playwright node browser-check.js */
const http = require("node:http"), fs = require("node:fs"), path = require("node:path"), assert = require("node:assert/strict"), crypto = require("node:crypto")
const { chromium } = require(process.env.PLAYWRIGHT || "playwright"), F = require("./fixtures")
const CSP = "require-trusted-types-for 'script'; trusted-types app-only; script-src 'nonce-abc'; connect-src 'self'; object-src 'none'"
;(async () => {
  let seen
  const srv = http.createServer((q, r) => {
    if (q.url.startsWith("/youtubei/")) { seen = q; r.setHeader("content-type", "application/json"); return r.end(JSON.stringify(F.accountMenu.data)) }
    r.setHeader("content-type", "text/html"); r.setHeader("content-security-policy", CSP); r.setHeader("set-cookie", ["SAPISID=fake/value; Path=/", "SID=hidden; HttpOnly; Path=/"])
    r.end(`<title>t</title><script nonce="abc">const v={INNERTUBE_CONTEXT:{client:{clientName:"WEB_REMIX",clientVersion:"1"}},LOGGED_IN:true,SESSION_INDEX:"0",DATASYNC_ID:"1||"};window.ytcfg={get:(k)=>v[k]}</script>`)
  })
  await new Promise((r) => srv.listen(0, "127.0.0.1", r))
  const origin = `http://localhost:${srv.address().port}`, b = await chromium.launch(), p = await b.newPage()
  try {
    await p.goto(origin)
    await p.evaluate(fs.readFileSync(path.join(__dirname, "ytm.js"), "utf8")) // same mechanism family as WebView evaluateJavascript
    const out = await p.evaluate(async () => {
      const tryIt = (f) => { try { f(); return "allowed" } catch (e) { return "blocked: " + e.name } }
      const div = document.createElement("div"); document.body.append(div)
      return { account: await YTM.fromPage(window).account(), visibleCookies: document.cookie,
        innerHTML: tryIt(() => { div.innerHTML = "<b>x</b>" }), createElement: tryIt(() => { const e = document.createElement("b"); e.textContent = "x"; div.append(e) }),
        ownPolicy: tryIt(() => trustedTypes.createPolicy("mine", { createHTML: (s) => s })) }
    })
    console.log(JSON.stringify(out, null, 1)); console.log("cookie header sent:", seen.headers.cookie)
    const [, t, h] = /^SAPISIDHASH (\d+)_([0-9a-f]{40})$/.exec(seen.headers.authorization)
    assert.equal(h, crypto.createHash("sha1").update(`${t} fake/value ${origin}`).digest("hex"))
    assert.equal(out.account.email, "alex@example.com"); assert.match(seen.headers.cookie, /SID=hidden/); assert.match(out.innerHTML, /blocked/); assert.equal(out.createElement, "allowed")
    console.log("browser check passed", b.version())
  } finally { await b.close(); srv.close() }
})().catch((e) => { console.error(e); process.exit(1) })
