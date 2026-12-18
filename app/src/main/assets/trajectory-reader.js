((account) => {
  if (location.origin !== "https://ehall.nynu.edu.cn" || location.pathname !== "/dz2/index.html") return null;
  const frame = document.getElementById("template-container");
  let page;
  try { page = frame?.contentDocument; } catch { return null; }
  if (!page || page.location.pathname !== "/CUS_TEMPLATE_NYNU/pc/index.html") return null;
  const portalAccount = /学号\s*[：:]\s*([a-z0-9-]{4,40})/i.exec(page.body?.innerText || "")?.[1];
  if (!portalAccount) return null;
  if (portalAccount.toLowerCase() !== account.toLowerCase()) return {accountMismatch: true};
  const panel = page.querySelector(".xwgj-step");
  const fields = [];
  if (panel?.querySelector("h3")?.textContent.trim() === "轨迹明细") {
    let size = 0;
    for (const row of panel.querySelectorAll(".we-step__main")) {
      const time = row.querySelector(".we-step__title")?.textContent || "";
      const place = row.querySelector(".we-step__description")?.textContent || "";
      // The host will normalize these two fields; cap this bridge's wire copy, not individual valid rows.
      size += JSON.stringify([time, place]).length + 1;
      if (size > 119900) return null;
      fields.push([time, place]);
    }
  }
  return {accountVerified:true, fields};
})
