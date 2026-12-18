"use strict";
const $ = (id) => document.getElementById(id);
const paths = {
  bolt: '<path d="m13 2-8 12h6l-1 8 9-12h-6z"/>',
  washer: '<rect x="4" y="3" width="16" height="18" rx="3"/><path d="M4 8h16m-12-2h1m6 0h1"/><circle cx="12" cy="14" r="3.5"/>',
  chart: '<path d="M4 4v16h16M8 16v-3m5 3V9m5 7V5"/>',
  drop: '<path d="M12 3c3.6 4.3 6 7.6 6 10.4A6 6 0 0 1 6 13.4C6 10.6 8.4 7.3 12 3Z"/>',
  scan: '<path d="M8 4H4v4m12-4h4v4M4 16v4h4m12-4v4h-4M4 12h16"/>',
  star: '<path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-3-5.6 3 1.1-6.2L3 9.6l6.2-.9Z"/>',
  bell: '<path d="M18 8a6 6 0 0 0-12 0c0 4-1 6-2 8h16c-1-2-2-4-2-8Zm-8 12a2 2 0 0 0 4 0"/>',
  profile:
    '<circle cx="12" cy="8" r="3.6"/><path d="M4 21v-2a8 8 0 0 1 16 0v2"/>',
  cats: '<circle cx="5" cy="9" r="1.7"/><circle cx="9" cy="5" r="1.7"/><circle cx="15" cy="5" r="1.7"/><circle cx="19" cy="9" r="1.7"/><path d="M5 15a7 7 0 0 0 14 0c0-3-3-6-7-6s-7 3-7 6Z"/>',
  home: '<path d="m3 10 9-7 9 7v10H3z"/><path d="M9 20v-6h6v6"/>',
  grid: '<rect x="3" y="5" width="18" height="16" rx="3"/><path d="M7 3v4m10-4v4M3 10h18m-12 3v5m6-5v5"/>',
  tasks:
    '<rect x="5" y="5" width="14" height="16" rx="3"/><rect x="9" y="3" width="6" height="4" rx="1"/><path d="m8 13 2 2 5-5"/>',
  time: '<circle cx="12" cy="12" r="9"/><path d="M12 7v6l4 2"/>',
  pin: '<path d="M19 10c0 5-7 11-7 11S5 15 5 10a7 7 0 1 1 14 0Z"/><circle cx="12" cy="10" r="2"/>',
  book: '<path d="M12 6C9 4 5 4 2 5v13c3-1 7-1 10 1 3-2 7-2 10-1V5c-3-1-7-1-10 1Zm0 0v13"/>',
  refresh:
    '<path d="M20 7v5h-5M4 17v-5h5"/><path d="M5 8a8 8 0 0 1 13-3l2 4M4 15l2 4a8 8 0 0 0 13-3"/>',
  arrow: '<path d="m9 5 7 7-7 7"/>',
  type: '<path d="M3 7V4h10v3M8 4v15m-3 0h6m3-8V9h7v2m-3-2v10m-2 0h4"/>',
  swap: '<path d="M4 7h15m-4-4 4 4-4 4M20 17H5m4-4-4 4 4 4"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8h.01"/>',
  more: '<path stroke-width="3" stroke-linecap="round" d="M5 12h.01m6.99 0h.01m6.99 0h.01"/>',
  import: '<path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4"/>',
};
const icon = (name) =>
  '<svg class="ico" aria-hidden="true" viewBox="0 0 24 24">' +
  paths[name] +
  "</svg>";
function setFoldExpanded(button, body, open) {
  button.setAttribute("aria-expanded", String(open));
  body.classList.toggle("expanded", open);
  body.toggleAttribute("inert", !open);
  if (open) body.removeAttribute("aria-hidden");
  else body.setAttribute("aria-hidden", "true");
}

// Local electricity fallback; the existing Kotlin scope and document guards still own all requests.
const nativeApp = location.pathname === "/android_asset/index.html";
const swipeMotion = matchMedia("(prefers-reduced-motion: reduce)");
const activeSchoolAccount = window.campusSeed?.owner || "";
const validTermKey = term => typeof term === "string" && /^\d{4}-[12]$/.test(term);
let tab = "power", connection = "", loggingOut = false, timer, startedPowerShell = false;
let accountStatus = "", schoolBusy = false, homeworkBusy = false;
const autoSync = readAcademicCache("nynu-auto-sync") !== false;

function validSchoolAccount(account) {
  return typeof account === "string" && /^[\da-z-]{4,40}$/i.test(account);
}
function readAcademicCache(key) {
  try { return JSON.parse(localStorage.getItem(key)); }
  catch { return null; }
}

function currentAcademicTerm() {
  const start = termStart(zhDate());
  if (!start) return "";
  const autumn = start.slice(5, 7) >= "08";
  return (Number(start.slice(0, 4)) - (autumn ? 0 : 1)) + "-" + (autumn ? 1 : 2);
}

const providers = {
  account: {label: "学校账号", user: "学号", icon: "grid", purpose: "同步本学期课表", progress: "正在同步课表…", success: "课表已同步"},
  grades: {label: "学校账号", user: "学号", icon: "book", purpose: "查询入学以来的本人有效成绩", progress: "正在同步成绩…", success: "成绩已同步"},
  curriculum: {label: "学校账号", progress: "正在检索培养方案…", success: "培养方案已获取"},
  classroom: {label: "学校教务", success: "查询完成"},
  chaoxing: {label: "学习通", user: "手机号", icon: "book", purpose: "同步本学期的待做作业", progress: "正在同步作业…", success: "作业已同步"},
  "school-cookie": {label: "学校账号", user: "学号", icon: "profile", purpose: "同步姓名与学号", progress: "正在同步学校账号…", success: "学校账号已同步"},
  "learning-cookie": {label: "学习通", progress: "正在更新 Cookie…", success: "学习通 Cookie 已更新"},
};
const learningKind = kind => kind === "chaoxing" || kind === "learning-cookie";

function render() {
  document.querySelector('meta[name="theme-color"]').content =
    document.documentElement.dataset.theme === "light" ? "#e7edf7" : "#2b3036";
  $("main").innerHTML = dormPower.page();
  updateSyncClocks();
}
function applyTheme() {
  const theme = resolvedTheme();
  document.documentElement.dataset.theme = theme;
  if (nativeApp) window.CampusAccount?.setBarTheme?.(theme === "light");
  render();
}
window.refreshSystemTheme = () => {
  if (themeMode === "system" && resolvedTheme() !== document.documentElement.dataset.theme) applyTheme();
};

function openNativeTool(name) {
  if (connection || loggingOut || $("required-update").open) return false;
  const host = window.NativeCampus;
  switch (name) {
    case "grid":
      if (typeof host?.openTimetable !== "function") return false;
      host.openTimetable(); return true;
    case "library":
      if (typeof host?.openPublicCatalogue !== "function") return false;
      host.openPublicCatalogue(); return true;
    case "ac":
      if (typeof host?.openClimateRemote !== "function") return false;
      host.openClimateRemote(); return true;
    default: return false;
  }
}
function got(name) {
  if (name === "power") {
    render(); window.scrollTo(0,0); return true;
  }
  if (name === "home") {
    trackUsage("module", "home");
    window.NativeCampus?.close?.(); return true;
  }
  return openNativeTool(name);
}
function openSchoolLogin() { window.NativeCampus?.close?.(); }
function act(action) {
  if (typeof action !== "string") return;
  if (action === "close") { closeSheet(); return; }
  if (action.startsWith("power-")) { dormPower.action(action); return; }
  if (action === "go-home" || action === "go-grid") { got(action.slice(3)); return; }
  if (action === "go-library") { openNativeTool("library"); return; }
}
window.dismissOrHome = () => {
  if ($("required-update").open) return true;
  if ($("dialog").open) { closeSheet(); return true; }
  return got("home");
};
window.openWidgetPage = page => page === "grid" || page === "home" ? got(page) : false;
window.openShortcutPage = page => page === "home" ? got(page) : openNativeTool(page);

function startPowerShell() {
  if (startedPowerShell) return;
  startedPowerShell = true;
  const seed = window.campusSeed;
  if (seed?.module !== "power" || seed.page !== "power" || !validSchoolAccount(activeSchoolAccount)) {
    window.NativeCampus?.close?.();
    return;
  }
  document.addEventListener("click", event => {
    const button = event.target.closest("[data-act]");
    if (button && !button.disabled) act(button.dataset.act);
  });
  document.addEventListener("input", event => {
    if (event.target.id === "dorm-room-search") dormPower.search(event.target);
  });
  $("dialog").addEventListener("click", event => { if (event.target === $("dialog")) closeSheet(); });
  $("dialog").addEventListener("cancel", event => { event.preventDefault(); closeSheet(); });
  $("dialog").addEventListener("close", () => {
    if ($("dialog").open) return;
    dormPower.closePicker();
    sheetMotion?.cancel();
    sheetMotion = null;
    sheetView = "";
    sheetClosing = false;
  });
  themeMedia.addEventListener("change", window.refreshSystemTheme);
  applyTheme();
  beginOptionalServices();
  queueMicrotask(() => {
    if (syncHistory.account?.needsLogin) notice("学校登录状态可能已过期，下次刷新会自动重登", 5000);
  });
}
