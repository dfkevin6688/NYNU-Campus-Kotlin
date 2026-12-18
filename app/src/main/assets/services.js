"use strict";

const network = window.CampusAccount;
const serviceConfigured = () => !!network?.serviceConfigured?.();
const versionLabel = () => network?.appVersion?.() || "0.2";
const requests = new Map();
let requestId = 0;
function callService(operation, value = "") {
  return new Promise((resolve, reject) => {
    if (!serviceConfigured()) { reject(new Error("当前安装包还未配置服务")); return; }
    const id = String(++requestId);
    requests.set(id, {resolve, reject});
    if (operation === "install") network.installUpdate(id);
    else network.serviceRequest(id, operation, typeof value === "string" ? value : JSON.stringify(value));
  });
}
window.serviceResult = (id, data, error) => {
  const request = requests.get(id);
  if (!request) return;
  requests.delete(id);
  if (error === "upgrade_required") {
    requireAppUpdate();
    request.reject(new Error("请先更新南师一览"));
  } else if (error) request.reject(new Error(error));
  else request.resolve(data);
};

const consentKey = "nynu-stats-consent";
const queueKey = "nynu-stats-queue";
let consent = readAcademicCache(consentKey);
let statsQueue = readAcademicCache(queueKey);
let statsUploading = false;
let statsEpoch = 0;
let statsTimer;
function randomId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2,"0"));
  return [hex.slice(0,4), hex.slice(4,6), hex.slice(6,8), hex.slice(8,10), hex.slice(10)].map(part => part.join("")).join("-");
}
function stableInstallId() {
  try {
    const token = network?.bindingToken?.() || "";
    if (/^bind-[a-f0-9]{64}$/.test(token)) return token;
  } catch {}
  return randomId();
}
function storeStats() {
  try { localStorage.setItem(queueKey, JSON.stringify(statsQueue)); } catch {}
}
const telemetryKinds = {
  open:["app"], module:["home","grid","tasks","profile","grades","exams","power","library","trajectory","curriculum","classroom","ac","cats"],
  login_ok:["account","grades","chaoxing","school-cookie","learning-cookie"],
  login_fail:["account","grades","chaoxing","school-cookie","learning-cookie"],
  sync_ok:["account","grades","chaoxing","school-cookie","learning-cookie"],
  sync_fail:["account","grades","chaoxing","school-cookie","learning-cookie"],
};
function trackUsage(event, target) {
  if (!network || consent !== true || !statsQueue || !telemetryKinds[event]?.includes(target)) return;
  const day = zhDate();
  const version = versionLabel();
  const old = statsQueue.events.find(row => row.day === day && row.version === version && row.event === event && row.target === target);
  if (old) old.n = Math.min(old.n + 1, 500);
  else if (statsQueue.events.length < 280) statsQueue.events.push({day,version,event,target,n:1});
  storeStats();
  if (!statsTimer) statsTimer = setTimeout(() => { statsTimer = null; uploadStats(); }, 15000);
}
async function uploadStats() {
  if (!serviceConfigured() || consent !== true || !statsQueue || statsUploading) return;
  const earliest = Date.now() - 31 * DAY;
  const start = dayNumber(zhDate(new Date(earliest)));
  statsQueue.events = statsQueue.events.filter(row => dayNumber(row.day) >= start);
  if (statsQueue.batch?.events.some(row => dayNumber(row.day) < start)) {
    // A previously accepted batch may be awaiting a retry acknowledgement.
    statsQueue.batch = null;
  }
  if (!statsQueue.batch && statsQueue.events.length) {
    const version = statsQueue.events[0].version;
    const events = [];
    statsQueue.events = statsQueue.events.filter(row => {
      if (row.version !== version || events.length >= 150) return true;
      const {day,event,target,n} = row;
      events.push({day,event,target,n});
      return false;
    });
    statsQueue.batch = {batch:randomId(),install:statsQueue.install,version,events};
  }
  storeStats();
  if (!statsQueue.batch) return;
  statsUploading = true;
  const epoch = statsEpoch;
  try {
    const reply = await callService("stats", statsQueue.batch);
    if (consent && statsEpoch === epoch && reply.accepted) {
      statsQueue.batch = null;
      const stable = stableInstallId();
      if (statsQueue.install !== stable) statsQueue.install = stable;
      storeStats();
    }
  } catch {}
  finally { if (statsEpoch === epoch) statsUploading = false; }
}
function setStatsConsent(enabled) {
  try {
    localStorage.setItem(consentKey, JSON.stringify(enabled));
    if (enabled && consent !== true) {
      statsQueue = {install:stableInstallId(),events:[],batch:null};
      storeStats();
    }
  } catch {}
  consent = enabled;
  if (!enabled) {
    statsEpoch++;
    statsUploading = false;
    clearTimeout(statsTimer);
    statsTimer = null;
    statsQueue = null;
    try { localStorage.removeItem(queueKey); } catch {}
    network?.cancelStatistics?.();
  } else {
    trackUsage("open", "app");
    trackUsage("module", tab);
  }
  const firstDialog = $("sheet").querySelector("[data-act='stats-enable']");
  if (firstDialog) $("dialog").close();
  render();
}
function promptStatsAfterSchoolLogin() {
  if (!network || consent !== null || !validSchoolAccount(activeSchoolAccount) || $("dialog").open) return;
  openSheet("是否共享使用数据？",
    '<div class="usage-consent-copy"><p>同意后会通过设备码统计启动次数、功能使用次数、应用版本，以及登录和同步是否成功。不统计具体学生人数。</p>' +
    '<p>不会共享学号、密码、课表、成绩、作业或电量。不同意不影响使用，可在「我的 → 隐私」随时更改。</p></div>',
    '<button class="tinybtn consent-cancel" data-act="stats-disable" autofocus>不共享</button>' +
    btn("同意共享", "stats-enable", "tinybtn consent-enable"), false);
  $("dialog").addEventListener("close", () => {
    if (consent === null) setStatsConsent(false);
  }, {once:true});
}
function beginOptionalServices() {
  if (!network) return;
  if (consent === true && !statsQueue && window.campusSeed) {
    statsQueue = {install:stableInstallId(), events:[], batch:null};
    storeStats();
  }
  if (consent === true && !statsQueue) setStatsConsent(false);
  if (consent === true && statsQueue && !statsQueue.batch) {
    const stable = stableInstallId();
    if (statsQueue.install !== stable) {
      statsQueue.install = stable;
      storeStats();
    }
  }
  if (consent === true) {
    trackUsage("open", "app");
    trackUsage("module", tab);
  }
  refreshRules();
}
document.addEventListener("visibilitychange", () => { if (!document.hidden) uploadStats(); });
window.addEventListener("online", uploadStats);
setInterval(uploadStats, 60000);
document.addEventListener("change", event => {
  if (event.target.id === "usage-stats") setStatsConsent(event.target.checked);
});

const ruleStorageKey = "nynu-assessment-rules";
const approvedRules = readAcademicCache(ruleStorageKey) || {};
let refreshedRulesAt = 0;
function approvedCourseRule(term, code) {
  if (!code) return null;
  return approvedRules[term]?.find(row => row.course.toLowerCase() === String(code).toLowerCase()) || null;
}
async function refreshRules() {
  const term = currentAcademicTerm();
  if (!serviceConfigured() || !validTermKey(term) || Date.now() - refreshedRulesAt < 300000) return;
  refreshedRulesAt = Date.now();
  try {
    const data = await callService("rules", term);
    if (data.term !== term || !Array.isArray(data.rules) ||
        !data.rules.every(row => /^[A-Za-z0-9_-]{1,64}$/.test(row.course) && ["考试","考查"].includes(row.method))) return;
    approvedRules[term] = data.rules;
    localStorage.setItem(ruleStorageKey, JSON.stringify(approvedRules));
    render();
  } catch {}
}
let proposedCourse = null;
function showAssessmentFeedback(code, term) {
  if (!serviceConfigured()) {
    openSheet("考核方式有误", "当前测试包还未配置反馈服务。");
    return;
  }
  proposedCourse = {course:code,term};
  openSheet("考核方式有误", "选择你确认的考核方式。反馈包含课程代码和学期，由管理员审核后生效。",
    btn("建议改为考试", "feedback-exam") + btn("建议改为考查", "feedback-review"));
}
async function submitFeedback(method) {
  if (!proposedCourse) return;
  const feedback = {...proposedCourse,method};
  proposedCourse = null;
  openSheet("考核方式反馈", "正在提交…");
  try {
    await callService("feedback", feedback);
    if ($("dialog").open) openSheet("考核方式反馈", "已提交，等待管理员审核。");
  } catch (error) {
    if ($("dialog").open) openSheet("提交失败", esc(error.message),
      btn("重试", method === "考试" ? "feedback-exam" : "feedback-review"));
    proposedCourse = {course:feedback.course,term:feedback.term};
  }
}

const suggestionTypes = [
  ["feature", "新增功能"], ["improvement", "改进建议"], ["issue", "问题反馈"]
];
let suggestionToken = "";
function feedbackDeviceToken() {
  if (!suggestionToken) {
    const key = "nynu-suggestion-device";
    suggestionToken = localStorage.getItem(key) || randomId();
    localStorage.setItem(key, suggestionToken);
  }
  return suggestionToken;
}
let suggestionDraft = null;
let suggestionSent = null;
let suggestionSending = false;
function showAppSuggestion() {
  const configured = serviceConfigured();
  const disabled = suggestionSending ? " disabled" : "";
  const [category, categoryLabel] = suggestionTypes.find(([value]) => value === suggestionDraft?.category) || suggestionTypes[0];
  const options = suggestionTypes.map(([value, label]) =>
    '<button type="button" data-act="app-suggestion-type-' + value + '" aria-pressed="' + (value === category) + '">' +
    label + '</button>').join("");
  openSheet("进度反馈", '<div class="app-suggestion">' +
    '<p>将你填写的内容发送给作者。请勿填写学号、密码等个人信息。</p>' +
    '<div class="suggestion-picker" data-category="' + category + '">' +
    '<span id="suggestion-type-label">类型</span>' +
    '<button class="suggestion-type-toggle" type="button" data-act="app-suggestion-types" aria-expanded="false" ' +
    'aria-controls="suggestion-options" aria-labelledby="suggestion-type-label suggestion-current-type"' + disabled + '>' +
    '<span id="suggestion-current-type">' + categoryLabel + '</span>' + icon("arrow") + '</button>' +
    '<div class="suggestion-type-menu" id="suggestion-options" role="group" aria-labelledby="suggestion-type-label" inert>' +
    '<div><div class="suggestion-menu-surface">' + options + '</div></div></div></div>' +
    '<label>内容<textarea name="suggestion-message" rows="5" maxlength="500" placeholder="写下你的想法，最多 500 字"' +
    disabled + '>' + esc(suggestionDraft?.message || "") + '</textarea></label>' +
    '<p class="foot" role="status">' + (suggestionSending ? "正在发送…" :
      configured ? "" : "此安装包尚未配置反馈服务。") + '</p></div>',
    configured ? '<button type="button" class="tinybtn" data-act="send-app-suggestion"' + disabled + '>' +
      (suggestionSending ? "正在发送…" : "发送给作者") + '</button>' : "");
}

function toggleSuggestionTypes(category = "") {
  const picker = $("sheet").querySelector(".suggestion-picker");
  if (!picker || suggestionSending || !$("dialog").open) return;
  const toggle = picker.querySelector(".suggestion-type-toggle");
  if (category) {
    const choice = suggestionTypes.find(([value]) => value === category);
    if (!choice) return;
    picker.dataset.category = category;
    $("suggestion-current-type").textContent = choice[1];
    for (const option of $("suggestion-options").querySelectorAll("button")) {
      option.setAttribute("aria-pressed", option.dataset.act === "app-suggestion-type-" + category);
    }
    toggle.focus({preventScroll:true});
  }
  const expanded = !category && toggle.getAttribute("aria-expanded") === "false";
  toggle.setAttribute("aria-expanded", expanded);
  $("suggestion-options").inert = !expanded;
}

async function sendAppSuggestion() {
  const fields = $("sheet").querySelector(".app-suggestion");
  if (!fields || !$("dialog").open || suggestionSending || !serviceConfigured()) return;
  const category = fields.querySelector(".suggestion-picker").dataset.category;
  const message = fields.querySelector("textarea").value.trim();
  if (!message || !suggestionTypes.some(([value]) => value === category)) {
    fields.querySelector('[role="status"]').textContent = "请填写反馈内容。";
    fields.querySelector("textarea").focus();
    return;
  }
  if (suggestionDraft?.message !== message || suggestionDraft?.category !== category) {
    suggestionDraft = {id: randomId(), category, message};
  }
  suggestionSending = true;
  showAppSuggestion();
  try {
    const response = await callService("suggestion", {...suggestionDraft, token: feedbackDeviceToken()});
    if (response?.accepted !== true) throw new Error("服务器未确认收到反馈");
    suggestionSent = suggestionDraft.id;
    suggestionDraft = null;
    if ($("dialog").open && $("sheet").querySelector(".app-suggestion")) {
      openSheet("进度反馈", "已发送给作者。",
        btn("取消本次反馈", "cancel-suggestion", "tinybtn consent-cancel"));
    }
  } catch {
    if ($("dialog").open && $("sheet").querySelector(".app-suggestion")) {
      suggestionSending = false;
      showAppSuggestion();
      $("sheet").querySelector('.app-suggestion [role="status"]').textContent = "发送失败，内容已保留，可以重试。";
    }
  } finally {
    suggestionSending = false;
  }
}

async function cancelAppSuggestion() {
  if (!suggestionSent) return;
  const id = suggestionSent;
  try {
    const response = await callService("suggestionCancel", {id, token: feedbackDeviceToken()});
    if (response?.accepted !== true) throw new Error("服务器未确认取消");
    suggestionSent = null;
    if ($("dialog").open) openSheet("进度反馈", "已取消本次反馈。");
  } catch {
    if ($("dialog").open) {
      openSheet("进度反馈", "取消失败，请稍后重试。",
        btn("重试取消", "cancel-suggestion", "tinybtn consent-cancel"));
    }
  }
}

async function checkForUpdate() {
  if (!serviceConfigured()) {
    openSheet("检查更新", "当前版本 " + esc(versionLabel()) + "。此安装包尚未配置更新服务。");
    return;
  }
  openSheet("检查更新", "正在查询版本…");
  try {
    const update = await callService("update");
    if (update.required) { showRequiredUpdate(update); return; }
    if (!$("dialog").open) return;
    if (update.published === false) {
      openSheet("检查更新", "当前版本 " + esc(update.currentVersion) + "。暂未发布可下载的更新。");
      return;
    }
    const notes = '<p class="update-notes">' + esc(update.notes) + '</p>';
    openSheet(update.available ? "发现更新" : "已是最新版本",
      "<p>" + esc(update.currentVersion) + (update.available ? " → " + esc(update.versionName) : "") + "</p>" + notes,
      update.available ? btn("下载安装包", "download-update") : "");
  } catch (error) {
    if ($("dialog").open) openSheet("检查更新", esc(error.message), btn("重试", "check-update"));
  }
}
async function downloadUpdate() {
  openSheet("下载更新", "正在下载并核对安装包…");
  try {
    await callService("install");
    if ($("dialog").open) openSheet("安装更新", "请在安卓系统安装界面确认。");
  } catch (error) {
    if ($("dialog").open) openSheet("安装更新", esc(error.message), btn("重新下载", "download-update"));
  }
}


let updateCheck;
let lastUpdateCheck = 0;

function showRequiredUpdate(update, message) {
  const dialog = document.getElementById("required-update");
  dialog.querySelector(".update-notes").textContent = update?.notes || "";
  const status = dialog.querySelector("[role=status]");
  status.textContent = message || (update ? "请更新至 " + update.versionName + " 后继续使用。" : "正在查询可用的更新…");
  const action = dialog.querySelector("button");
  action.textContent = update ? "立即更新" : "重新检查";
  action.disabled = !update && !message;
  action.onclick = async () => {
    if (!update) { requireAppUpdate(); return; }
    action.disabled = true;
    status.textContent = "正在下载并核对安装包…";
    try {
      await callService("install");
      status.textContent = "请在安卓系统安装界面确认。";
    } catch (error) {
      status.textContent = error.message;
    } finally {
      action.disabled = false;
    }
  };
  if (!dialog.open) dialog.showModal();
}

function checkUpdateOnLaunch() {
  if (!serviceConfigured()) return Promise.resolve(null);
  if (!updateCheck) {
    lastUpdateCheck = Date.now();
    updateCheck = callService("update").then(update => {
      if (update.required) showRequiredUpdate(update);
      else {
        document.getElementById("required-update").close();
        // OTA 自检：装了旧包也要能发现，每天最多提示一次（只提示，不挡使用）。
        promptAvailableUpdate(update);
      }
      return update;
    }).finally(() => { updateCheck = null; });
  }
  return updateCheck;
}

/** 有新版本但还没到强制更新时，一天提醒一次。 */
function promptAvailableUpdate(update) {
  if (!update || !update.available || update.required) return;
  const key = "nynu-update-notified";
  const today = typeof zhDate === "function" ? zhDate() : new Date().toISOString().slice(0, 10);
  try {
    if (localStorage.getItem(key) === today) return;
    localStorage.setItem(key, today);
  } catch { return; }
  if (typeof notice !== "function") return;
  notice("发现新版本 " + (update.versionName || "") + "，可在「我的 → 检查更新」安装", 4200);
}

function requireAppUpdate() {
  showRequiredUpdate();
  checkUpdateOnLaunch().catch(() => showRequiredUpdate(null, "暂时无法检查更新，请检查网络后重试。"));
}

document.getElementById("required-update").addEventListener("cancel", event => event.preventDefault());
function checkUpdateWhenVisible() {
  if (window.NativeCampus) return;
  if (!document.hidden && Date.now() - lastUpdateCheck >= 60000) {
    checkUpdateOnLaunch().catch(() => {});
  }
}
document.addEventListener("visibilitychange", checkUpdateWhenVisible);
checkUpdateWhenVisible();
