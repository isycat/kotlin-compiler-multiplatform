// Runs the program in a web page and prints what it says: `node web-test.cjs <chrome|msedge|chromium> [<directory>]`, after
// `gradlew webImage`, with playwright-core.
const {chromium} = require("playwright-core")
const fs = require("node:fs")
const http = require("node:http")
const path = require("node:path")
const directory = path.resolve(process.argv[3] || path.join(__dirname, "build/webImage"))
const types = {".js": "text/javascript", ".wasm": "application/wasm"}
const server = http.createServer((request, response) => {
    const name = path.basename(request.url)
    if (!name) return response.setHeader("content-type", "text/html").end('<link rel="icon" href="data:,"><script src="modules.js"></script>')
    if (!types[path.extname(name)]) return response.writeHead(404).end()
    response.setHeader("content-type", types[path.extname(name)])
    fs.createReadStream(path.join(directory, name)).pipe(response)
})
server.listen(0, "127.0.0.1", async () => {
    const browser = await chromium.launch({channel: process.argv[2] || "chrome"})
    try {
        const page = await browser.newPage()
        page.on("console", message => console.log(message.text()))
        page.on("pageerror", error => console.error(error))
        await page.goto("http://127.0.0.1:" + server.address().port)
        await page.evaluate(() => GraalVM.run([], new GraalVM.Config()).then(() => {}))
    } catch (error) {
        console.error(error)
        process.exitCode = 1
    } finally {
        await browser.close()
        server.close()
    }
})
