// Trial, not to be kept: how deep code may nest in WebKit, with two builds of the page's compiler, cold and warm.
const {webkit} = require("playwright-core")
const http = require("node:http"), fs = require("node:fs"), path = require("node:path")
const parentheses = n => "(".repeat(n) + "1" + ")".repeat(n), lambdas = n => "run { ".repeat(n) + "1" + " }".repeat(n)
async function one(dir, warm) {
    const server = http.createServer((q, r) => {
        const name = q.url.slice(1)
        if (!name) { r.setHeader("content-type", "text/html"); return r.end('<script src="browser.js"></script>') }
        if (!fs.existsSync(path.join(dir, name))) return r.writeHead(404).end()
        r.setHeader("content-type", name.endsWith(".js") ? "application/javascript" : name.endsWith(".wasm") ? "application/wasm" : "application/octet-stream")
        fs.createReadStream(path.join(dir, name)).pipe(r)
    })
    await new Promise(done => server.listen(0, "127.0.0.1", done))
    const browser = await webkit.launch(), page = await browser.newPage()
    await page.goto("http://127.0.0.1:" + server.address().port)
    const right = async code => (await page.evaluate(q => globalThis.dittoK2(q), JSON.stringify(["check", [["Use.kt", "package p\nval deep = " + code]]]))) === "[]"
    const deepest = async nest => { let n = 2; while (n < 200 && await right(nest(n))) n += 2; return n - 2 }
    await right("1")
    const line = []
    for (let i = 0; i < warm; i++) await right(lambdas(8) + " + listOf(1).map { it + " + i + " }.sum()")
    for (let i = 0; i < 5; i++) { line.push([await deepest(lambdas), await deepest(parentheses)].join("/")); await new Promise(d => setTimeout(d, 1500)) }
    console.log(dir, "warmed by", warm, "- lambdas/parentheses that fit, five times:", line.join("  "))
    await browser.close(); server.close()
}
(async () => { for (let i = 0; i < 3; i++) for (const warm of [0, 60]) for (const dir of process.argv.slice(2)) await one(dir, warm).catch(e => console.log(dir, warm, String(e))) ; process.exit() })()
