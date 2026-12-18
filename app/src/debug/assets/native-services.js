(() => {
  if (window.nynuAction) return;
  const host = window.NativeCampus;
  if (campusSeed.module !== "power" || campusSeed.page !== "power") { host.close(); return; }
  let last = "", timer = 0;
  const style = document.createElement("style");
  style.textContent = "#nav,body>.shell>header,.academic-back{display:none!important}body{padding-bottom:0!important}body.native-sheet #main{visibility:hidden}";
  document.head.appendChild(style);
  const label = node => (node?.innerText || node?.textContent || "").replace(/\s+/g," ").trim();
  function publish() {
    timer = 0;
    try {
      const dialog = $("dialog").open;
      if (tab !== "power") { host.close(); return; }
      const data = dormPower.nativeState();
      const web = dialog && !data.choices && !data.sheet;
      const timings = Object.entries(syncHistory)
        .filter(([kind,r]) => Object.prototype.hasOwnProperty.call(providers,kind) && Number.isFinite(r?.at) && Number.isFinite(r.elapsed) && r.elapsed >= 0)
        .sort((a,b) => b[1].at-a[1].at).slice(0,6)
        .map(([kind,r]) => ({name:providers[kind].label, at:r.at, ms:r.elapsed, automatic:!!r.automatic,
          phases:(Array.isArray(r.phases) ? r.phases : []).filter(p => p && Object.prototype.hasOwnProperty.call(syncStages,p.id) &&
            Number.isFinite(p.duration) && p.duration > 0).slice(0,16).map(p => ({name:syncStages[p.id], ms:p.duration}))}));
      const json = JSON.stringify({data,web,auto:autoSync,stats:consent,timings,
        toast:$("toast").classList.contains("show") ? label($("toast")) : ""});
      if (json !== last) { host.update(json); last = json; }
    } catch {
      last = "";
      if (tab === "profile") host.close();
      else host.update(JSON.stringify({web:true,data:{}}));
    }
  }
  function schedule() {
    if (!timer) timer = setTimeout(publish,40);
  }
  function back() {
    if ($("dialog").open) dismissOrHome();
    else host.close();
  }
  // Only a requested, bundled native floor reaches this original read-only operation.
  // Room entries return to the native picker through the existing Host callback.
  window.nynuReadDormRoomChoices = (id, choice) => {
    if (tab !== "power" || $("dialog").open || sheetClosing ||
        connection || loggingOut || !validSchoolAccount(activeSchoolAccount) ||
        typeof id !== "string" || !/^native-rooms-\d{1,20}-\d{1,20}$/.test(id) ||
        typeof choice?.areaId !== "string" || !/^\d{1,20}$/.test(choice.areaId) ||
        typeof choice.buildId !== "string" || !/^\d{1,20}$/.test(choice.buildId) ||
        typeof choice.compCode !== "string" || !/^\d{0,20}$/.test(choice.compCode) ||
        typeof window.CampusAccount?.powerQuery !== "function") return false;
    window.CampusAccount.powerQuery(id, "rooms", JSON.stringify({
      areaId:choice.areaId,buildId:choice.buildId,compCode:choice.compCode
    }), activeSchoolAccount);
    return true;
  };
  window.nynuAction = a => {
    try {
      if (a === "back") { back(); return; }
      if (a === "pick") act("power-pick");
    } finally { schedule(); }
  };
  new MutationObserver(() => {
    schedule();
  }).observe(document.body,{childList:true,subtree:true,characterData:true,
    attributes:true,attributeFilter:["open","disabled","hidden","inert"]});
  new MutationObserver(schedule).observe($("toast"),{attributes:true,attributeFilter:["class"]});
  got("power",false);
  publish();
})();
