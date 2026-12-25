// Runs only on the official sports homepage. The WebView handles its own session.
function readFitnessScore(path, year, request) {
    if (location.origin !== "https://nysyty.nynu.edu.cn") return false;
    const previous = window.__nynuFitnessRead;
    if (previous) previous.abort.abort();
    const read = { request, abort: new AbortController(), reply: null };
    window.__nynuFitnessRead = read;
    fetch(path, {
        method: "POST",
        mode: "same-origin",
        credentials: "same-origin",
        redirect: "error",
        cache: "no-store",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({ year_num: String(year), sign: "" }),
        signal: read.abort.signal
    }).then(async response => {
        if (response.status === 401 || response.status === 403) return { kind: "login" };
        if (!response.ok) return { kind: "network" };
        const body = await response.text();
        return body.length <= 65536 ? { kind: "body", body } : { kind: "format" };
    }).then(reply => {
        if (window.__nynuFitnessRead === read) read.reply = reply;
    }).catch(() => {
        if (window.__nynuFitnessRead === read) read.reply = { kind: "network" };
    });
    return true;
}
