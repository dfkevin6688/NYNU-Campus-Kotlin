// 通用 UI 小工具：toast、按钮、标题、面板、转义，从 app.js 拆出。

function notice(s, duration = 1800) {
  $("toast").textContent = s;
  $("toast").classList.add("show");
  clearTimeout(timer);
  if (duration) timer = setTimeout(() => $("toast").classList.remove("show"), duration);
}
const btn = (label, action, cl = "tinybtn") =>
  '<button class="' + cl + '" data-act="' + action + '">' + label + "</button>";
const title = (a, b, extra = "") =>
  '<div class="heading"><div><h1>' +
  a +
  '</h1>' + (b ? '<p class="subtitle">' + b + "</p>" : "") + "</div>" +
  extra +
  "</div>";
const panel = (name, label, extra = "") =>
  '<div class="panelhead"><div class="inline"><span class="iconbox">' +
  icon(name) +
  "</span><h2>" +
  label +
  "</h2></div>" +
  extra +
  "</div>";
const esc = (s) =>
  String(s).replace(
    /[&<>"']/g,
    (c) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        c
      ],
  );

// 首屏渲染完再做非首页的活：有 requestIdleCallback 就等空闲，否则退 200ms。
function afterPaint(task, delay = 200) {
  if (typeof requestIdleCallback === "function") requestIdleCallback(() => task(), {timeout: 1200});
  else setTimeout(task, delay);
}

function dryerEntry() {
  if (!nativeApp || typeof window.CampusAccount?.openAlipay !== "function") return "";
  return todayUtilityCard("吹风机", "scan", '<p class="today-mini-empty">用支付宝扫一扫</p>',
    "dryer-scan", "扫一扫", "", "dryer");
}

function refreshButton(label, action, {loading = false, disabled = loading, text = "", style = "tinybtn"} = {}) {
  return '<button type="button" class="' + style + ' refresh-button' + (text ? "" : " refresh-icon") +
    '" data-act="' + action + '" aria-label="' + esc(loading ? label + "，正在读取" : label) + '" title="' + esc(label) +
    '"' + (disabled || loading ? ' disabled' : '') + (loading ? ' aria-busy="true"' : '') +
    '>' + icon("refresh") + (text ? '<span>' + esc(text) + '</span>' : '') + '</button>';
}

function todayUtilityCard(label, glyph, content, action, link, control = "", cardId = "") {
  return '<section class="card today-square-card"' + (cardId ? ' data-card="' + esc(cardId) + '"' : "") +
    ' aria-label="' + esc(label) + '">' +
    '<div class="today-card-head"><h2>' + icon(glyph) + esc(label) + '</h2>' + control + '</div>' + content +
    '<div class="today-mini-footer">' + btn(esc(link) + " " + icon("arrow"), action) + '</div></section>';
}

function libraryEntry() {
  if (!nativeApp || typeof window.NativeCampus?.openPublicCatalogue !== "function") return "";
  return todayUtilityCard("图书馆", "book", '<p class="today-mini-empty">查询馆藏和位置</p>',
    "go-library", "检索图书", "", "library");
}
