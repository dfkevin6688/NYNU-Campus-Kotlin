// Operate the same visible resource tile a student would select after VPN login.
(() => {
  if (location.origin !== "https://vpn.nynu.edu.cn" || !["/", "/index.html"].includes(location.pathname)) return false;
  if (window.__nynuOpenedAcademic) return true;
  const labels = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  while (labels.nextNode()) {
    const text = labels.currentNode;
    const tile = text.parentElement;
    if (text.data.trim() === "教务管理系统" && tile?.getClientRects().length) {
      window.__nynuOpenedAcademic = true;
      tile.click();
      return true;
    }
  }
  return false;
})()
