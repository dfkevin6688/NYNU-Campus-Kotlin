// Read only the official campus-location notice; the host checks the fixed HTTPS top-level portal.
(() => {
  if (document.readyState !== "complete") return null;
  const body = document.body?.innerText || "";
  return body.split(/\r?\n/).some(line => {
    const text = line.normalize("NFKC").replace(/\s/g, "").replace(/[。.!！]$/, "");
    return /^您在校内,?无需登录VPN(?:[,;]请直接访问校内资源)?$/.test(text);
  });
})()
