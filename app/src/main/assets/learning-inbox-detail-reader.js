// Official page bridge: only return requested identifier values, never page URLs or body text.
((allowedKeys) => {
  if (!location.hostname.endsWith(".chaoxing.com") || location.protocol !== "https:") return null;
  const course = ((document.body?.innerText || "") + "\n" + (document.title || ""))
    .match(/《([^》]{1,170})》/)?.[1]?.trim() || "";
  const values = [], seen = new Set();
  const accept = address => {
    let url;
    try { url = new URL(address, location.href); } catch { return; }
    for (const [key, value] of url.searchParams) {
      const name = key.toLowerCase();
      if (!value || !allowedKeys.includes(name) || seen.has(name)) continue;
      seen.add(name);
      values.push([name, value]);
    }
  };
  accept(location.href);
  for (const link of [...document.querySelectorAll("a[href]")].slice(0, 80))
    accept(link.getAttribute("href"));
  return {course, values};
})
