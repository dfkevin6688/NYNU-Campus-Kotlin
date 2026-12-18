"use strict";

const syncStages = {
  connect: "连接服务",
  login: "检查登录",
  verify: "等待官方验证",
  open: "打开目标页面",
  read: "读取与校验",
  save: "保存到本机",
};
const syncHistoryKey = "nynu-sync-results-v1";
const syncHistory = readAcademicCache(syncHistoryKey) || {};
let currentSync = null;
let detailsKind = "";

function syncDate(ms) {
  return new Date(ms).toLocaleString("zh-CN", {timeZone: "Asia/Shanghai", hour12: false});
}
function syncDuration(ms) {
  if (ms > 0 && ms < 1000) return "不足 1 秒";
  const seconds = Math.floor(ms / 1000);
  return seconds < 60 ? seconds + " 秒" : Math.floor(seconds / 60) + " 分 " + seconds % 60 + " 秒";
}
function beginSync(kind, automatic) {
  const now = performance.now();
  currentSync = {kind, automatic, started: now, phases: [{id:"connect", started:now}]};
}
window.accountStage = stage => {
  if (!currentSync || !Object.hasOwn(syncStages, stage)) return;
  const latest = currentSync.phases.at(-1);
  const sequence = Object.keys(syncStages);
  if (sequence.indexOf(stage) <= sequence.indexOf(latest.id)) return;
  const now = performance.now();
  latest.duration = now - latest.started;
  currentSync.phases.push({id:stage, started:now});
  if (!$("dialog").open) render();
  updateSyncClocks();
};
window.accountStep = detail => {
  if (!currentSync || typeof detail !== "string" || detail === currentSync.detail) return;
  currentSync.detail = detail;
  updateSyncClocks();
};
function persistSyncResults() {
  try { localStorage.setItem(syncHistoryKey, JSON.stringify(syncHistory)); } catch {}
}
function finishSync(message, needsLogin = false) {
  if (!currentSync) return;
  const {kind, automatic, started, phases, detail} = currentSync;
  const now = performance.now();
  const hadCache = kind === "account" ? !!personal :
    kind === "chaoxing" ? !!homework : kind === "grades" ? !!cachedGrades() : false;
  syncHistory[kind] = {
    automatic, message, needsLogin, hadCache, detail, at: Date.now(), elapsed: now - started,
    phases: phases.map(phase => ({id:phase.id, duration:phase.duration ?? now - phase.started})),
  };
  currentSync = null;
  persistSyncResults();
  updateSyncClocks();
}
function clearSyncResults(...kinds) {
  kinds.forEach(kind => delete syncHistory[kind]);
  persistSyncResults();
}
const syncNames = {account:"学校课表",chaoxing:"学习通作业",grades:"成绩", "school-cookie":"学校会话", "learning-cookie":"学习通会话"};

const syncProgressProfileOnly = kind => kind === "account" || kind === "chaoxing";
function syncCard(kind, includeSuccess = false) {
  if (syncProgressProfileOnly(kind) && tab !== "profile") return "";
  const active = currentSync?.kind === kind ? currentSync : null;
  const last = syncHistory[kind];
  if (!active && (!last || last.needsLogin && !learningKind(kind) && kind !== "account" || !includeSuccess && !last.message)) return "";
  const step = (active || last).phases.at(-1).id;
  const label = active ? syncStages[step] : last.message
    ? (last.needsLogin ? "需要重新登录" : last.automatic ? "自动同步失败" : !last.hadCache ? "首次同步失败" : "同步失败")
    : "上次同步成功";
  const sub = active ? '<span data-sync-step></span><span data-sync-elapsed></span>' :
    last.message ? esc(syncStages[step] + " · " + last.message) : syncDate(last.at);
  let time = "";
  if (!active && last.message && last.hadCache) {
    const cached = kind === "account" ? Date.parse(personal?.importDate) :
      kind === "chaoxing" ? homework?.synced : cachedGrades()?.synced;
    if (Number.isFinite(cached)) time = "<small>显示上次保存的数据 · " + syncDate(cached) + "</small>";
  }
  return '<section class="card sync-card"><div><strong>' + syncNames[kind] + " · " + esc(label) +
    "</strong><small>" + sub + "</small>" + time + "</div>" + btn("详情", "sync-detail-" + kind) + "</section>";
}
function syncEmpty(kind) {
  if (kind === "account" && tab !== "profile") return "";
  const linked = kind === "chaoxing" ? learningConnected : validSchoolAccount(activeSchoolAccount);
  const active = currentSync?.kind === kind;
  const label = active && (!syncProgressProfileOnly(kind) || tab === "profile") ? "同步进行中" : linked || active ? "暂无可查看的数据" :
    kind === "chaoxing" ? "登录学习通后查看作业" : kind === "grades" ? "登录学校账号后查看成绩" : "登录学校账号后查看课表";
  const action = kind === "chaoxing" ? "learning-login" : kind === "grades" ? "sync-grades" : "school-login";
  return '<div class="empty data-empty"><p>' + label + "</p>" +
    (active ? "" : btn(linked ? "立即同步" : kind === "chaoxing" ? "登录学习通" : "登录学校账号", action)) + "</div>";
}
function showSyncDetail(kind) {
  if (syncProgressProfileOnly(kind) && tab !== "profile") return;
  detailsKind = kind;
  openSheet(syncNames[kind] + "同步详情", '<div id="sync-log"></div>',
    currentSync ? "" : btn(syncHistory[kind]?.needsLogin ? "重新登录" : "重试同步", "sync-retry-" + kind));
  updateSyncClocks();
}
function updateSyncClocks() {
  if (currentSync) {
    document.querySelectorAll("[data-sync-step]").forEach(node => {
      node.textContent = currentSync.detail ? currentSync.detail + " · " : "";
    });
    document.querySelectorAll("[data-sync-elapsed]").forEach(node => {
      node.textContent = "已用 " + syncDuration(performance.now() - currentSync.started);
    });
  }
  const log = document.getElementById("sync-log");
  if (!log || !$("dialog").open || (syncProgressProfileOnly(detailsKind) && tab !== "profile")) return;
  const active = currentSync?.kind === detailsKind ? currentSync : null;
  const last = syncHistory[detailsKind];
  if (!(active || last)) return;
  const rows = (active || last).phases.map(phase => "<dt>" + syncStages[phase.id] + "</dt><dd>" +
    syncDuration(phase.duration ?? performance.now() - phase.started) + "</dd>").join("");
  const status = last ? (last.message || "同步成功") + " · " + syncDate(last.at) : "尚无已完成的同步";
  const detail = (active || last).detail;
  log.innerHTML = '<p>' + (active ? "进行中 · 已用 " + syncDuration(performance.now() - active.started) :
    "总耗时 " + syncDuration(last.elapsed)) + '</p>' + (detail ? '<p class="foot">' + esc(detail) + '</p>' : '') +
    '<dl class="course-details">' + rows + '</dl><p class="foot">最后结果 · ' + esc(status) + "</p>";
}
setInterval(updateSyncClocks, 1000);

