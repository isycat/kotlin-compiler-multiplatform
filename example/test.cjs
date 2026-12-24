// Opens the example (example/build/page) in a browser and edits its code: `node example/test.cjs <chrome|msedge|chromium|firefox|webkit>`, with playwright-core.
const {chromium, firefox, webkit} = require("playwright-core")
const fs = require("node:fs")
const http = require("node:http")
const path = require("node:path")
const assert = require("node:assert/strict")
const dir = path.join(__dirname, "build/page")
const types = {".html": "text/html", ".js": "text/javascript", ".wasm": "application/wasm"}
const launch = name => ({firefox, webkit})[name]?.launch() ?? chromium.launch({channel: name})
const server = http.createServer((request, response) => {
    const file = path.join(dir, request.url === "/" ? "index.html" : path.normalize(request.url))
    if (!file.startsWith(dir) || !fs.existsSync(file)) return response.writeHead(404).end()
    response.setHeader("content-type", types[path.extname(file)] ?? "application/octet-stream")
    fs.createReadStream(file).pipe(response)
})
server.listen(0, "127.0.0.1", async () => {
    const browser = await launch(process.argv[2] || "chrome")
    try {
        const page = await browser.newPage()
        await page.goto("http://127.0.0.1:" + server.address().port)
        const problem = page.locator("#problems li")
        await problem.waitFor({timeout: 120000})
        assert.match(await problem.innerText(), /^3: error: .*\((TYPE_MISMATCH|INITIALIZER_TYPE_MISMATCH)\)$/)
        await page.fill("#code", "fun twice(n: Int) = n * 2\n\nval answer: Int = twice(21)")
        await page.getByText("No problems.").waitFor({timeout: 30000})
        console.log("The example finds the mistake, and that it is put right.")
    } catch (error) {
        console.error(error)
        process.exitCode = 1
    } finally {
        await browser.close()
        server.close()
    }
})
