// 弹层与页面切换动画：showSheetDialog / openSheet / closeSheet / got，从 app.js 拆出。

let pageEntrance = null;
function animatePageEntry() {
  pageEntrance?.cancel();
  pageEntrance = null;
  if (swipeMotion.matches) return;
  const target = $("main");
  if (!target?.animate) return;
  pageEntrance = target.animate([
    {opacity:.86, transform:"translate3d(0,5px,0)"},
    {opacity:1, transform:"translate3d(0,0,0)"}
  ], {duration:175, easing:"cubic-bezier(.22,.7,.34,1)"});
}
let sheetMotion = null, sheetView = "", sheetClosing = false;
let sheetToken = 0, sheetCloseTimer = null;
function clearSheetCloseTimer() {
  if (sheetCloseTimer !== null) clearTimeout(sheetCloseTimer);
  sheetCloseTimer = null;
}
function showSheetDialog(d, view) {
  if ($("required-update").open) return;
  ++sheetToken;
  clearSheetCloseTimer();
  const opening = !d.open;
  const switching = sheetView !== view || sheetClosing;
  if (opening || switching) {
    sheetMotion?.cancel();
    sheetMotion = null;
    sheetClosing = false;
    d.scrollTop = 0;
  }
  sheetView = view;
  if (opening) d.showModal();
  if ((!opening && !switching) || swipeMotion.matches || !d.animate) return;
  const target = opening ? d : $("sheet");
  sheetMotion = target.animate([
    {opacity:opening ? 0 : .72, transform:"translateY(" + (opening ? 14 : 5) + "px)"},
    {opacity:1, transform:"translateY(0)"}
  ], {duration:opening ? 210 : 160, easing:"cubic-bezier(.22,.7,.34,1)"});
}
function closeSheet() {
  const d = $("dialog");
  if (!d.open || sheetClosing) return;
  const token = ++sheetToken;
  sheetMotion?.cancel();
  sheetMotion = null;
  if (swipeMotion.matches || !d.animate) { d.close(); return; }
  let animation;
  try {
    animation = d.animate([
      {opacity:1, transform:"translateY(0)"},
      {opacity:0, transform:"translateY(10px)"}
    ], {duration:130, easing:"ease-in", fill:"forwards"});
  } catch {
    d.close();
    return;
  }
  sheetClosing = true;
  sheetMotion = animation;
  let settled = false;
  const finish = () => {
    if (settled || token !== sheetToken || sheetMotion !== animation) return;
    settled = true;
    clearSheetCloseTimer();
    sheetMotion = null;
    sheetClosing = false;
    try { animation.cancel(); } finally { if (d.open) d.close(); }
  };
  // Older WebViews can omit the animation completion event.
  sheetCloseTimer = setTimeout(finish, 350);
  animation.onfinish = finish;
}
function openSheet(label, body, actions = "", includeClose = true) {
  if ($("required-update").open) return;
  const d = $("dialog");
  $("sheet").innerHTML =
    '<span class="demo">' +
    (label === "冬夏作息"
      ? "学校校历"
      : label === "导入我的课表"
        ? "课表"
        : "南师一览") +
    "</span><h2>" +
    label +
    "</h2><div class=\"sheet-body\">" +
    body +
    '</div><div class="actions">' +
    actions +
    (includeClose ? btn("关闭", "close") : "") +
    "</div>";
  showSheetDialog(d, label);
}
