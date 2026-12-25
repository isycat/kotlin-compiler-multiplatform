// Checks the page's compiler (build/page, or the directory given) in a browser: `node page-test.cjs <chrome|msedge|chromium|firefox|webkit> [<directory>]`,
// with playwright-core.
const {chromium, firefox, webkit} = require("playwright-core")
const fs = require("node:fs")
const http = require("node:http")
const path = require("node:path")
const assert = require("node:assert/strict")
const dir = path.resolve(process.argv[3] || path.join(__dirname, "build/page"))
const assets = new Set(fs.readdirSync(dir))
const launch = name => ({firefox, webkit})[name]?.launch() ?? chromium.launch({channel: name})
const server = http.createServer((req, res) => {
    const name = req.url.slice(1)
    if (!name) {
        res.setHeader("content-type", "text/html")
        res.end('<link rel="icon" href="data:,"><script src="browser.js"></script>')
        return
    }
    if (!assets.has(name)) return res.writeHead(404).end()
    res.setHeader("content-type", name.endsWith(".html") ? "text/html" : name.endsWith(".js") ? "application/javascript" :
        name.endsWith(".wasm") ? "application/wasm" : "application/octet-stream")
    fs.createReadStream(path.join(dir, name)).pipe(res)
})
server.listen(0, "127.0.0.1", async () => {
    let browser
    const timeout = setTimeout(() => browser?.close(), 120000)
    try {
        browser = await launch(process.argv[2] || "chrome")
        const page = await browser.newPage()
        page.on("console", m => console.log(m.text()))
        page.on("pageerror", e => console.error(e))
        await page.goto("http://127.0.0.1:" + server.address().port)
        await page.evaluate(() => addEventListener("dittok2", event => globalThis.told = event.detail))
        const api = "package p\nfun twice(x: Int) = x * 2"
        async function ask(what, text, ...numbers) {
            const start = Date.now()
            const response = await page.evaluate(request => globalThis.dittoK2(request),
                JSON.stringify([what, [["Api.kt", api], ["Use.kt", text]], ...numbers]))
            console.log(what, Date.now() - start, "ms", response.slice(0, 300))
            return JSON.parse(response)
        }
        const check = text => ask("check", text)
        const use = "package p\n// 🌳\nval n: Int = twice(missing)"
        const found = await check(use)
        assert.deepEqual(found.map(d => d.slice(0, 5)), [[1, "UNRESOLVED_REFERENCE", true, use.indexOf("missing"), use.indexOf("missing") + 7]])
        assert.deepEqual(await page.evaluate(() => globalThis.told), {ready: true})
        assert.deepEqual(await check(use.replace("missing", "2")), [])
        assert.equal((await check(use.replace("missing", "true")))[0][1], "ARGUMENT_TYPE_MISMATCH")
        assert.deepEqual((await ask("check", use, 1)).map(d => d[1]), ["UNRESOLVED_REFERENCE"])
        assert.deepEqual(await ask("check", use, 0), [])
        assert.ok((await check("package p\nfun incomplete(")).some(d => d[1] === "SYNTAX"))
        const list = "package p\nval all = listOf(twice(1)).fi"
        assert.ok((await ask("complete", list, 1, list.length - 2, list.length)).some(o => o[0] === "filter" && o[3] === "filter {  }"))
        assert.match((await ask("describe", list, 1, list.indexOf("twice")))[0], /^fun twice\(x: Int\)/)
        // Nested code has the compiler deep in its own calls. How deep fits is the browser's: WebKit's stack is the smallest, and
        // holds less until it has optimised the code: 20 lambdas at once may fail there, and are right when they come two at a time, as
        // when they are typed. The deepest are only asked of the others.
        const parentheses = depth => "package p\nval deep = " + "(".repeat(depth) + "1" + ")".repeat(depth)
        const lambdas = depth => "package p\nval deep = " + "run { ".repeat(depth) + "1" + " }".repeat(depth)
        for (const [nested, name, most] of [[parentheses, "parentheses", 150], [lambdas, "lambdas", 40]])
            for (const depth of [most / 5, most / 2, most]) {
                if (process.argv[2] === "webkit" && depth < most)
                    for (let less = 2; less < depth; less += 2) assert.deepEqual(await check(nested(less)), [])
                const found = await check(nested(depth))
                console.log(depth, name + ":", String(found).slice(0, 100) || "right")
                if (depth < most || process.argv[2] !== "webkit") assert.deepEqual(found, [])
            }
        // Code it can't manage is answered, not hung on, and the next request is answered right.
        const long = "package p\nval sum = 1" + " + 1".repeat(3000)
        console.log("3,000 terms:", String(await check(long)).slice(0, 100))
        assert.deepEqual(await check(use.replace("missing", "2")), [])
        // The page that uses it.
        await page.goto("http://127.0.0.1:" + server.address().port + "/index.html")
        const problem = page.locator("#problems li")
        await problem.waitFor({timeout: 60000})
        assert.match(await problem.innerText(), /^3: error: .*\((TYPE_MISMATCH|INITIALIZER_TYPE_MISMATCH)\)$/)
        await page.fill("#code", "fun twice(n: Int) = n * 2\n\nval answer: Int = twice(21)")
        await page.getByText("No problems.").waitFor({timeout: 30000})
        console.log("The page finds the mistake, and that it is put right.")
    } catch (error) {
        console.error(error)
        process.exitCode = 1
    } finally {
        clearTimeout(timeout)
        await browser?.close()
        server.close()
    }
})
