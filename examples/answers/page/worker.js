// The compiler's worker (browser.js starts it). Tells how much of it has loaded, then answers each request in turn.
importScripts("k2.js")
const size = K2_SIZE // unpacked: a page gets it compressed
async function load() {
    const response = await fetch("k2.wasm")
    if (!response.ok) throw Error("K2 could not be loaded (" + response.status + ")")
    const counted = response.clone().body.getReader()
    ;(async () => {
        for (let loaded = 0; ;) {
            const {done, value} = await counted.read()
            if (done) return
            loaded += value.length
            postMessage({loaded, size})
        }
    })().catch(() => {}) // compiling meets the same failure, and tells of it
    const config = new GraalVM.Config()
    config.wasm_module = await WebAssembly.compileStreaming(response)
    await GraalVM.run([], config)
    if (!globalThis.k2Answer) throw Error("K2 did not start")
}
load().then(() => {
    onmessage = event => {
        let answer
        try {
            answer = k2Answer(event.data)
        } catch (error) {
            answer = JSON.stringify(String(error)) // as the compiler tells of its own failures
        }
        postMessage({answer})
    }
    postMessage({ready: true})
}, error => postMessage({failed: String(error)}))
