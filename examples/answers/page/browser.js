// Gives the page globalThis.dittoK2: one K2 session in a worker of its own. Only the compiler is fetched, editor text stays in the page.
// While it loads, the window gets "dittok2" events, their detail {loaded, size} in bytes, {ready: true} or {failed: why}.
(() => {
    const base = new URL(".", document.currentScript.src)
    // A browser without garbage collected WebAssembly has no K2: the smallest module with a struct type.
    if (!WebAssembly.validate(new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 3, 1, 95, 0]))) return
    let worker, ready, pending, failed, timer
    const queue = []
    function fail(error) {
        clearTimeout(timer)
        failed = error
        worker?.terminate()
        pending?.reject(error)
        pending = undefined
        for (const item of queue.splice(0)) item.reject(error)
        dispatchEvent(new CustomEvent("dittok2", {detail: {failed: error.message}}))
    }
    function start() {
        worker = new Worker(new URL("worker.js", base))
        worker.onerror = event => fail(Error(event.message || "K2 could not be loaded"))
        worker.onmessage = ({data}) => {
            if (data.failed) return fail(Error(data.failed))
            if ("answer" in data) {
                clearTimeout(timer)
                pending.resolve(data.answer)
                pending = undefined
            } else {
                ready = data.ready
                dispatchEvent(new CustomEvent("dittok2", {detail: data}))
            }
            pump()
        }
    }
    function pump() {
        if (failed || pending || !queue.length) return
        if (!worker) start()
        if (!ready) return
        pending = queue.shift()
        timer = setTimeout(() => fail(Error("K2 stopped responding")), 120000)
        worker.postMessage(pending.request)
    }
    globalThis.dittoK2 = request => {
        let item
        const reply = new Promise((resolve, reject) => {
            if (failed) return reject(failed)
            item = {request, resolve, reject}
            queue.push(item)
            pump()
        })
        // A running request must still consume its reply. Drop superseded queued edits immediately.
        reply.cancel = () => {
            const index = queue.indexOf(item)
            if (index >= 0) queue.splice(index, 1)
        }
        return reply
    }
})()
