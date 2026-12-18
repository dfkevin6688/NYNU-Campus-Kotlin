// 电费（宿舍电量）页面：从 app.js 拆出的第一块，单独成文件方便定位。
// 依赖 app.js / academics.js 里的全局函数，调用发生在渲染时，加载顺序为 power-page.js → app.js。

const dormPower = (() => {
  const roomKey = "nynu-power-room", readingKey = "nynu-power-reading";
  const field = value => typeof value === "string" || typeof value === "number" ? String(value).trim().slice(0, 160) : "";
  const validDate = value => typeof value === "number" && value > 0 && Number.isFinite(new Date(value).getTime());
  const nativeMeter = window.campusSeed?.module === "power" && typeof window.NativeCampus?.dormCache === "function";
  let binding = "", ledger = null;
  function meterData(op = "load", payload = null) {
    const room = getRoom();
    if (!room) return null;
    const key = JSON.stringify([room.areaId,room.buildId,room.roomId]);
    if (op === "load" && key === binding && ledger) return ledger;
    if (op === "load" && !payload) {
      // Only the room selected before the upgrade may import the old unpartitioned ledger.
      const legacy = readAcademicCache(historyKey)?.points;
      payload = {reading:readAcademicCache(readingKey),points:Array.isArray(legacy) ? legacy.slice(-2000) : []};
    }
    let value;
    try {
      value = JSON.parse(NativeCampus.dormCache(op, JSON.stringify(room), JSON.stringify(payload)));
      if (!Array.isArray(value?.points)) throw error("cache");
    } catch {
      issueText = "本机电量记录暂时无法读取或保存";
      return null;
    }
    binding = key;
    ledger = value;
    return value;
  }
  const getReading = () => {
    const result = nativeMeter ? meterData()?.reading : readAcademicCache(readingKey);
    return result && /^\d+\.\d{2}$/.test(result.power) && validDate(result.at) ? result : null;
  };
  const getRoom = () => {
    const result = readAcademicCache(roomKey);
    return result && ["areaId","areaName","buildId","roomId","roomName"].every(key => field(result[key])) ? result : null;
  };
  const localStamp = at => {
    const fields = new Intl.DateTimeFormat("en-GB", {
      timeZone:"Asia/Shanghai", month:"2-digit", day:"2-digit", hour:"2-digit", minute:"2-digit", hourCycle:"h23"
    }).formatToParts(at);
    const part = name => fields.find(entry => entry.type === name)?.value || "";
    return part("month") + "-" + part("day") + " " + part("hour") + ":" + part("minute");
  };
  const powerSupported = () => nativeApp && typeof window.CampusAccount?.powerQuery === "function";
  const schoolLinked = () => validSchoolAccount(activeSchoolAccount);
  const otherBusy = () => !!connection || loggingOut;
  const settlementText = "官方每日 22:40–次日 02:30 结算，期间电费暂时无法查询。";
  const settlementUnavailable = "22:40–02:30 不可用";
  const settling = () => {
    const fields = new Intl.DateTimeFormat("en-GB", {
      timeZone:"Asia/Shanghai", hour:"2-digit", minute:"2-digit", hourCycle:"h23"
    }).formatToParts(new Date());
    const part = name => Number(fields.find(entry => entry.type === name)?.value || 0);
    const minutes = part("hour") * 60 + part("minute");
    return minutes >= 22 * 60 + 40 || minutes < 2 * 60 + 30;
  };
  const error = code => Object.assign(new Error(code), {code});
  const parse = value => { if (typeof value !== "string") return value; try { return JSON.parse(value); } catch { return null; } };
  let current = null, serial = 0, generation = 0, wizard = null, code = "", reading = false, issueText = "";
  const folds = {log: false, top: false};
  function toggleFold(key) {
    if (!(key in folds)) return;
    folds[key] = !folds[key];
    const button = document.querySelector('[data-act="power-toggle-' + key + '"]');
    const body = document.getElementById("dorm-fold-" + key);
    if (!button || !body) return;
    setFoldExpanded(button, body, folds[key]);
  }
  function fold(key, iconName, label, tag, body) {
    const open = folds[key];
    return '<section class="card dorm-fold">' +
      '<button type="button" class="dorm-fold-head" data-act="power-toggle-' + key + '"' +
      ' aria-expanded="' + open + '" aria-controls="dorm-fold-' + key + '">' +
      '<span class="iconbox">' + icon(iconName) + "</span><strong>" + label + "</strong>" +
      (tag ? '<span class="dorm-tag">' + tag + "</span>" : "") +
      '<span class="dorm-chevron">' + icon("arrow") + "</span></button>" +
      '<div id="dorm-fold-' + key + '" class="dorm-fold-body' + (open ? " expanded" : "") + '"' +
      (open ? "" : ' inert aria-hidden="true"') + ">" +
      '<div class="dorm-fold-inner">' + body + "</div></div></section>";
  }
  function request(mode, params = {}) {
    if (!powerSupported()) return Promise.reject(error("upstream"));
    if (current || otherBusy()) return Promise.reject(error("busy"));
    return new Promise((resolve, reject) => {
      issueText = "";
      const id = "power-" + Date.now() + "-" + ++serial;
      // 原生侧上限 60 秒，自动登录时放宽到 90 秒；这里必须比它长，
      // 否则会在原生还在登录时提前放弃，用户看到的是误报失败。
      const timer = setTimeout(() => {
        if (current?.id === id) window.powerResult(id, null, {code:"upstream"});
      }, 95000);
      current = {id, timer, resolve, reject};
      try {
        if (nativeMeter && mode === "read") NativeCampus.readDorm(id, JSON.stringify(params));
        else window.CampusAccount.powerQuery(id, mode, JSON.stringify(params), activeSchoolAccount || "");
      }
      catch { window.powerResult(id, null, {code:"upstream"}); }
    });
  }
  window.powerResult = (id, data, problem) => {
    if (current?.id !== id) return;
    const job = current;
    clearTimeout(job.timer);
    current = null;
    const result = parse(data);
    const issue = parse(problem);
    const issueCode = result?.code || issue?.code || (typeof problem === "string" ? problem : "");
    issueText = (typeof problem === "string" && problem ? problem : result?.error ? String(result.error) : "").slice(0, 140);
    if (problem || result?.error || !result || (issueCode && issueCode !== "ok")) {
      job.reject(error(["login_required","room_missing","upstream","busy"].includes(issueCode) ? issueCode : "upstream"));
    } else job.resolve(result);
  };
  function clear() {
    generation++;
    binding = ""; ledger = null;
    wizard = null;
    code = "";
    reading = false;
    if (current) {
      const job = current;
      clearTimeout(job.timer);
      current = null;
      job.reject(error("cancelled"));
    }
    try { localStorage.removeItem(readingKey); localStorage.removeItem(roomKey); localStorage.removeItem(historyKey); } catch {}
  }
  const historyKey = "nynu-power-history";
  const DAYMS = 86400000;
  function getHistory() {
    const raw = nativeMeter ? meterData() : readAcademicCache(historyKey);
    const rows = Array.isArray(raw?.points) ? raw.points : [];
    return {points: rows.filter(row => Number.isFinite(row?.t) && Number.isFinite(row?.p)).slice(-2000)};
  }
  function saveHistory(points) {
    try { localStorage.setItem(historyKey, JSON.stringify({v:1, points})); } catch {}
  }
  function recordReading(power, at) {
    const {points} = getHistory();
    const last = points[points.length - 1];
    // 合并短时间内的同值查询，保留余额发生变化的读数。
    if (last && at >= last.t && at - last.t < 60000 && last.p === power) last.t = at;
    else points.push({t: at, p: power});
    saveHistory(points.slice(-2000));
  }
  // 电量只会因用电下降；一旦上升就是充值，不能计入消耗。
  function powerStats(points) {
    let consumed = 0, days = 0, intervals = 0;
    const tops = [];
    for (let i = 1; i < points.length; i++) {
      const a = points[i - 1], b = points[i];
      const dt = (b.t - a.t) / DAYMS;
      if (dt <= 0) continue;
      const change = Math.round((b.p - a.p) * 100) / 100;
      if (change > 0) { tops.push({t: b.t, delta: change}); continue; }
      if (!(dt >= 0.25)) continue;
      consumed -= change;
      days += dt;
      intervals++;
    }
    const rate = days > 0 ? consumed / days : null;
    const current = points.length ? points[points.length - 1].p : null;
    return {current, rate, tops, intervals, days: rate > 0 ? current / rate : null};
  }
  function sparkline(points) {
    const from = Date.now() - 7 * DAYMS;
    const rows = points.filter(row => row.t >= from);
    if (rows.length < 2) return "";
    const values = rows.map(row => row.p);
    const min = Math.min(...values), span = Math.max(0.1, Math.max(...values) - min);
    const w = 300, h = 118, pad = 12;
    const x = i => pad + (w - pad * 2) * (i / (rows.length - 1));
    const y = value => pad + (h - pad * 2) * (1 - (value - min) / span);
    const line = rows.map((row, i) => (i ? "L" : "M") + x(i).toFixed(1) + " " + y(row.p).toFixed(1)).join(" ");
    const lastX = x(rows.length - 1).toFixed(1), lastY = y(rows[rows.length - 1].p).toFixed(1);
    const area = line + " L" + lastX + " " + (h - pad) + " L" + pad + " " + (h - pad) + " Z";
    return '<svg class="dorm-spark" viewBox="0 0 ' + w + " " + h + '" role="img" aria-label="近七天电量走势">' +
      '<path class="dorm-spark-area" d="' + area + '"></path>' +
      '<path class="dorm-spark-line" d="' + line + '"></path>' +
      '<circle cx="' + lastX + '" cy="' + lastY + '" r="3.2"></circle></svg>';
  }
  function metric(value, label, hint = "") {
    return '<div class="dorm-metric"><b>' + esc(value) + '</b><span>' + esc(label) +
      (hint ? '<small>' + esc(hint) + '</small>' : '') + '</span></div>';
  }
  function page() {
    const back = btn("‹ 返回今天", "go-home", "tinybtn academic-back");
    if (!nativeApp) return back + title("宿舍电量", "此功能仅在安卓应用内可用");
    const room = getRoom();
    if (!room) {
      return back + title("宿舍电量", "还没有设置宿舍") +
        '<section class="card empty"><p>先选择一次宿舍。之后每次查询都会记录在本机，用来看日均用电和还能用几天。</p>' +
        btn("选择宿舍", "power-pick") + "</section>";
    }
    const {points} = getHistory();
    const stat = powerStats(points);
    const latest = points[points.length - 1];
    const cached = getReading();
    const balance = Number.isFinite(stat.current) ? stat.current : cached ? Number(cached.power) : null;
    const summary = [room.areaName, room.buildName, room.roomName].filter(Boolean).join(" · ");
    const empty = points.length < 2 || stat.rate == null;

    const head = '<section class="card dorm-head">' +
      '<div class="dorm-head-value">' + (balance == null ? "—" : balance.toFixed(2)) +
      '<small>度</small></div>' +
      '<div class="dorm-head-sub">' + (latest ? "最近查询 " + localStamp(latest.t) : "本机还没有查询记录") +
      "</div></section>";
    // 结算时段提示只在 22:40–02:30 出现，其余时间不占版面。
    const settlement = settling()
      ? '<p class="dorm-settlement active"><strong>结算时段</strong> ' + settlementText + " 当前正在结算，请 02:30 后再试。</p>"
      : "";

    const metrics = '<div class="dorm-metrics">' +
      metric(stat.rate == null ? "—" : stat.rate.toFixed(2), "日均用电", "度 / 天") +
      metric(stat.days == null ? "—" : stat.days.toFixed(1), "预计可用", "天") +
      metric(String(points.length), "本机记录", "次") + "</div>";

    const trend = sparkline(points);
    const trendCard = '<section class="card">' + panel("time", "近七天走势",
      stat.rate == null ? "" : '<span class="dorm-tag">' + stat.rate.toFixed(2) + " 度/天</span>") +
      (trend || '<p class="foot">最近七天至少需要两次查询才能画出走势。</p>') + "</section>";

    const rows = points.slice(-12).reverse().map((row, index, list) => {
      const prev = points[points.indexOf(row) - 1];
      const delta = prev ? Math.round((row.p - prev.p) * 100) / 100 : 0;
      const change = delta === 0 ? "" :
        delta > 0 ? '<span class="dorm-up">+' + delta.toFixed(2) + "</span>" :
        '<span class="dorm-down">-' + Math.abs(delta).toFixed(2) + "</span>";
      return '<li><span>' + esc(localStamp(row.t)) + "</span><b>" + row.p.toFixed(2) + " 度</b>" + change + "</li>";
    }).join("");
    const historyCard = fold("log", "tasks", "查询记录",
      points.length ? points.length + " 条" : "",
      rows ? '<ul class="dorm-log">' + rows + "</ul>" :
        '<p class="foot">还没有记录。点一次刷新就会记一条。</p>');

    const tops = stat.tops.slice(-5).reverse();
    const topCard = tops.length ? fold("top", "refresh", "充值记录", stat.tops.length + " 次",
      '<ul class="dorm-log">' + tops.map(row =>
        "<li><span>" + esc(localStamp(row.t)) + "</span><b>+" + row.delta.toFixed(2) + " 度</b></li>").join("") +
      "</ul>") : "";

    const actions = '<div class="dorm-actions">' +
      refreshButton("刷新电量", "power-read", {loading:reading, disabled:reading || otherBusy() || !!current, text:"刷新电量"}) +
      btn("更换宿舍", "power-pick") +
      btn("清除本机记录", "power-clear", "tinybtn") + "</div>";

    return back + title("宿舍电量", empty ? "再多查询几次就能算出日均" : summary) +
      '<div class="dorm-page">' + head + settlement + metrics + trendCard + historyCard + topCard + actions + "</div>";
  }
  function card() {
    if (!nativeApp) return "";
    const room = getRoom(), last = room && getReading();
    const main = last?.power || "—";
    let detail, label = "", action = "", disabled = false;
    if (!powerSupported()) detail = "此功能需要更新应用";
    else if (reading) { detail = "正在查询…"; label = "查询中"; action = "power-read"; disabled = true; }
    else if (otherBusy() || current || code === "busy") { detail = "正在同步其他数据，请稍后"; label = "刷新"; action = "power-read"; disabled = true; }
    else if (!schoolLinked() || code === "login_required") {
      detail = schoolLinked() ? "电费会话需要重新认证" : "需要先登录学校账号";
      label = "去登录"; action = "power-login";
    } else if (code) {
      detail = last ? (issueText || "刷新失败") + "，保留上次电量" :
        issueText || (code === "room_missing" ? "找不到该房间，请重新选择" : "查询失败，请重试");
      label = "重试"; action = room ? "power-read" : "power-pick";
    } else if (!room) {
      detail = "还没设置宿舍"; label = "选择宿舍"; action = "power-pick";
    } else {
      detail = last ? "" : "尚未查询";
      label = "刷新"; action = "power-read";
    }
    if (settling() && !detail) detail = settlementUnavailable;
    const control = !label ? "" : action === "power-read"
      ? refreshButton(label === "重试" ? "重试刷新宿舍电量" : "刷新宿舍电量", "power-read", {loading:reading, disabled})
      : disabled ? '<button type="button" class="tinybtn" disabled>' + esc(label) + "</button>"
      : btn(esc(label), action);
    const open = '<button type="button" class="dorm-power-open" data-act="power-detail">' +
      '<span class="dorm-power-value">' + esc(main) + (main === "—" ? "" : ' <small>度</small>') + "</span>" +
      (room ? '<span class="dorm-power-room">' + esc(room.roomName) + "</span>" : "") +
      (last ? '<span class="dorm-power-detail dorm-power-stamp">同步时间：<time datetime="' +
        esc(new Date(last.at).toISOString()) + '">' + esc(localStamp(last.at)) + "</time></span>" : "") +
      (detail ? '<span class="dorm-power-detail" role="status">' + esc(detail) + "</span>" : "") + "</button>";
    const heading = '<div class="today-card-head"><h2>' + icon("bolt") + '宿舍电量</h2>' + control + "</div>";
    const footer = '<div class="today-mini-footer">' + btn("查看全部 " + icon("arrow"), "power-detail") + "</div>";
    return '<section class="card dorm-power today-square-card" data-card="power" aria-label="宿舍电量">' + heading + open + footer + "</section>";
  }
  async function refresh() {
    const room = getRoom();
    if (!room || reading || otherBusy() || current || !powerSupported() || !schoolLinked()) return;
    if (settling()) {
      notice(settlementUnavailable);
      return;
    }
    const before = generation;
    reading = true;
    code = "";
    render();
    try {
      const {areaId, buildId, compCode, roomId} = room;
      const result = await request("read", {areaId,buildId,compCode,roomId});
      if (generation !== before) return;
      if (nativeMeter) {
        const active = getRoom();
        if (!active || active.areaId !== areaId || active.buildId !== buildId || active.roomId !== roomId)
          return;
        if (!meterData("record", {power:result.power,at:result.at})) throw error("upstream");
        if (field(result.roomName) && field(result.roomName) !== room.roomName)
          localStorage.setItem(roomKey, JSON.stringify({...room, roomName:field(result.roomName)}));
        return true;
      }
      const raw = field(result.power);
      if (!/^\d+(?:\.\d+)?$/.test(raw) || +raw >= 1e9 || !validDate(result.at)) throw error("upstream");
      if (field(result.roomName) && field(result.roomName) !== room.roomName) {
        localStorage.setItem(roomKey, JSON.stringify({...room,roomName:field(result.roomName)}));
      }
      localStorage.setItem(readingKey, JSON.stringify({power:Number(raw).toFixed(2),at:result.at}));
      recordReading(Number(Number(raw).toFixed(2)), result.at);
      return true;
    } catch (issue) {
      if (generation === before) {
        setCode(issue.code || "upstream");
      }
    } finally {
      if (generation === before) { reading = false; render(); }
    }
  }
  function setCode(next) {
    code = next;
    // A native busy response can outlive the JS sync flag. Re-enable manual retry without polling.
    if (next === "busy") {
      const before = generation;
      setTimeout(() => {
        if (before === generation && code === "busy") { code = ""; render(); }
      }, 1600);
    }
  }
  const mark = '<div data-dorm-picker>';
  const alive = state => wizard === state && $("dialog").open && !!$("sheet").querySelector("[data-dorm-picker]");
  const opts = (rows, type) => rows.map(({title,index}) => btn(esc(title), "power-"+type+"-"+index)).join("");
  function show(state, heading, body, actions = "") {
    if (wizard === state) openSheet(heading, mark + body + "</div>", actions);
  }
  function campuses(state) {
    state.step = "area";
    show(state, "选择校区", '<div class="dorm-options">'+ opts(state.areas,"area") +"</div>");
  }
  function buildings(state) {
    state.step = "build";
    state.rooms = [];
    state.floor = null;
    const rows = state.buildings.filter(row => row.areaId === state.area.id);
    show(state, "选择楼栋", "<p>"+esc(state.area.title)+"</p>" +
      (rows.length ? '<div class="dorm-options">'+opts(rows,"build")+"</div>" : "<p>该校区暂无楼栋。</p>"), btn("上一步","power-back-area"));
  }
  // Use the room number, not the building prefix; keep nonstandard labels available.
  // 兼容 A/B 座写法：X08A-01（A 座 1 楼）、X11-101、A101、101、101 室。
  function roomInfo(title) {
    const text = String(title || "").normalize("NFKC").trim().toUpperCase();
    const matched = text.match(/(\d{1,3})(?:\s*[室房])?$/u);
    if (!matched) return {floor: null, wing: ""};
    const digits = matched[1];
    const head = text.slice(0, matched.index);
    const wingMatched = head.match(/([A-Z])\s*[-‐‑‒–—−]?\s*$/u);
    const wing = wingMatched ? wingMatched[1] : "";
    const floor = digits.length >= 3 ? Number(digits[0]) : Number(digits);
    return {floor: Number.isSafeInteger(floor) && floor > 0 ? floor : null, wing};
  }
  function roomFloor(title) {
    return roomInfo(title).floor;
  }
  function floorLabel(floor, wing) {
    if (floor === null) return "其他房间";
    return wing ? wing + " 座 " + floor + " 楼" : floor + " 楼";
  }
  function washerLocation() {
    const room = validSchoolAccount(activeSchoolAccount) && getRoom();
    if (!room) return null;
    return {
      area: field(room.areaName),
      building: field(room.buildName),
      floor: Number.isSafeInteger(room.floor) && room.floor > 0 ? room.floor : roomFloor(field(room.roomName)),
    };
  }
  function floors(state) {
    state.step = "floor";
    state.floor = null;
    const groups = new Map();
    for (const room of state.rooms) {
      const {floor, wing} = roomInfo(room.title);
      const key = (wing || "") + "|" + (floor === null ? "x" : floor);
      if (!groups.has(key)) groups.set(key, {floor, wing, rooms: []});
      groups.get(key).rooms.push(room);
    }
    state.floors = [...groups.values()]
      .sort((a, b) => ((a.wing || "").localeCompare(b.wing || "")) || ((a.floor ?? Infinity) - (b.floor ?? Infinity)))
      .map((group, index) => {
        const label = floorLabel(group.floor, group.wing);
        group.rooms.sort((a, b) => String(a.title).localeCompare(String(b.title), "zh-Hans-CN", {numeric: true}));
        return {index, floor: group.floor, wing: group.wing, rooms: group.rooms, label, title: label + " · " + group.rooms.length + " 间"};
      });
    show(state, "选择楼层", "<p>"+esc(state.area.title+" · "+state.build.title)+"</p>" +
      (state.floors.length ? '<div class="dorm-options">'+opts(state.floors,"floor")+"</div>" : "<p>该楼栋暂无房间。</p>"),
      btn("上一步","power-back-build"));
  }
  function roomRows(state, value = "") {
    const q = value.trim().normalize("NFKC").toLowerCase();
    const matches = (state.floor?.rooms || []).filter(row => row.title.normalize("NFKC").toLowerCase().includes(q));
    if (!matches.length) return "<p>没有匹配的房间。</p>";
    return '<p>找到 '+matches.length+' 间' + (matches.length > 24 ? "，继续输入房号缩小范围" : "") +
      '</p><div class="dorm-options">'+opts(matches.slice(0,24),"room")+"</div>";
  }
  function roomsOnFloor(state, floor) {
    state.step = "room";
    state.floor = floor;
    show(state, "选择房间", "<p>"+esc(state.area.title+" · "+state.build.title+" · "+floor.label)+'</p><label for="dorm-room-search">按房号搜索</label>'
      + '<input id="dorm-room-search" class="dorm-search" type="search" placeholder="输入房号，例如 512" inputmode="numeric" autocomplete="off" maxlength="32">'
      + '<div id="dorm-room-results" aria-live="polite">'+roomRows(state)+"</div>", btn("上一步","power-back-floor"));
  }
  function direct(mode, params = {}) {
    return new Promise((resolve, reject) => {
      const previous = window.powerResult;
      const id = "dorm-" + Date.now() + "-" + Math.floor(Math.random() * 1e6);
      let done = false;
      const finish = (data, problem) => {
        if (done) return;
        done = true;
        clearTimeout(timer);
        window.powerResult = previous;
        const result = parse(data);
        const issue = parse(problem);
        const issueCode = result?.code || issue?.code || (typeof problem === "string" ? problem : "");
        if (problem || result?.error || !result || (issueCode && issueCode !== "ok")) {
          reject(error(["login_required", "room_missing", "upstream", "busy"].includes(issueCode) ? issueCode : "upstream"));
        } else resolve(result);
      };
      const timer = setTimeout(() => finish(null, "upstream"), 95000);
      window.powerResult = (rid, data, problem) => { if (rid === id) finish(data, problem); };
      try { window.CampusAccount.powerQuery(id, mode, JSON.stringify(params), activeSchoolAccount || ""); }
      catch { finish(null, "upstream"); }
    });
  }

  async function selectBuilding(state, build) {
    state.step = "loading-rooms";
    state.build = build;
    show(state, "选择楼层", "<p>正在读取房间…</p>");
    const localRooms = window.campusSeed?.dormitoryDirectory?.rooms?.[state.area.id + ":" + build.id];
    if (Array.isArray(localRooms) && localRooms.length) {
      state.rooms = localRooms.map((row,index) => ({index,id:field(row.roomId),title:field(row.title)}))
        .filter(row => row.id && row.title);
      floors(state);
      return;
    }
    try {
      const data = await direct("rooms", {areaId:state.area.id,buildId:build.id,compCode:build.compCode});
      if (!alive(state)) return;
      if (!Array.isArray(data.rooms)) throw error("upstream");
      state.rooms = data.rooms.slice(0,1500).map((row,index) => ({index,id:field(row?.roomId),title:field(row?.title)}))
        .filter(row => row.id && row.title);
      floors(state);
    } catch (issue) { pickFailed(state, issue.code); }
  }
  async function pick() {
    const local = window.campusSeed?.dormitoryDirectory;
    const hasLocal = !!(local && Array.isArray(local.areas) && local.areas.length);
    if (current || otherBusy() || !powerSupported() || (!schoolLinked() && !hasLocal)) return;
    const state = wizard = {step:"loading-areas"};
    code = "";
    show(state, "选择宿舍", "<p>正在读取校区和楼栋…</p>");
    if (hasLocal) {
      state.areas = local.areas.map((row,index) => ({index,id:field(row.id),title:field(row.name)}))
        .filter(row => row.id && row.title);
      state.buildings = (local.buildings || []).map((row,index) => ({index,id:field(row.buildId),
        areaId:field(row.areaId),compCode:field(row.compCode),title:field(row.title)}))
        .filter(row => row.id && row.areaId && row.title);
      if (!state.areas.length) pickFailed(state,"upstream");
      else campuses(state);
      return;
    }
    try {
      const data = await request("areas");
      if (!alive(state)) return;
      if (!Array.isArray(data.areas) || !Array.isArray(data.buildings)) throw error("upstream");
      state.areas = data.areas.map((row,index) => ({index,id:field(row?.id),title:field(row?.name)}))
        .filter(row => row.id && row.title);
      state.buildings = data.buildings.map((row,index) => ({index,id:field(row?.buildId),areaId:field(row?.areaId),
        compCode:field(row?.compCode),title:field(row?.title)})).filter(row => row.id && row.areaId && row.title);
      if (!state.areas.length) throw error("upstream");
      campuses(state);
    } catch (issue) { pickFailed(state,issue.code); }
  }
  function pickFailed(state, issue) {
    if (!alive(state)) return;
    wizard = null;
    closeSheet();
    setCode(issue || "upstream");
    render();
  }
  // Shared by compatibility UI and native picker. The existing local binding and
  // read flow stay in one owner; the native picker cannot submit an arbitrary meter.
  function savePickedRoom(area, build, room, floor, dismissLegacy) {
    try {
      if (nativeMeter && getRoom() && !meterData()) { notice("原房间记录未保存，请重试"); return false; }
      if (!nativeMeter) localStorage.removeItem(readingKey);
      localStorage.setItem(roomKey, JSON.stringify({areaId:area.id,areaName:area.title,buildId:build.id,
        buildName:build.title,compCode:build.compCode,roomId:room.id,roomName:room.title,floor,savedAt:Date.now()}));
    } catch { notice("无法保存宿舍，请重试"); return false; }
    if (nativeMeter) {
      binding = ""; ledger = null; issueText = "";
      meterData("load", {});
    }
    wizard = null;
    if (dismissLegacy) closeSheet();
    render();
    void refresh();
    return true;
  }
  function bindLocalRoom(choice, lease) {
    if (!nativeMeter || !powerSupported() || current || reading || otherBusy() ||
        typeof lease !== "string" || lease.length !== 36) return false;
    const local = window.campusSeed?.dormitoryDirectory;
    if (!choice || !Array.isArray(local?.areas) || !Array.isArray(local?.buildings)) return false;
    if (![choice.area, choice.building, choice.room].every(id => typeof id === "string" && /^\d{1,20}$/.test(id))) return false;
    const area = local.areas.find(row => row.id === choice.area);
    const build = local.buildings.find(row => row.areaId === choice.area && row.buildId === choice.building);
    const rooms = local.rooms?.[choice.area + ":" + choice.building];
    const room = Array.isArray(rooms) && rooms.find(row => row.roomId === choice.room);
    if (!area || !build || !room ||
        NativeCampus.commitDormPick?.(lease, choice.area, choice.building, choice.room) !== true) return false;
    code = "";
    return savePickedRoom({id:area.id,title:area.name}, {id:build.buildId,title:build.title,compCode:build.compCode},
        {id:room.roomId,title:room.title}, roomInfo(room.title).floor, false);
  }
  function action(action) {
    if (action === "power-detail") { got("power"); return; }
    if (action === "power-toggle-log") { toggleFold("log"); return; }
    if (action === "power-toggle-top") { toggleFold("top"); return; }
    if (action === "power-clear") {
      openSheet("清除查询记录", "只删除本机保存的查询历史，不影响电费余额和宿舍设置。",
        btn("确认清除", "power-clear-confirm"));
      return;
    }
    if (action === "power-clear-confirm") {
      if (nativeMeter) {
        if (!meterData("clear")) { notice("记录清除失败，请重试"); return; }
      } else {
        try { localStorage.removeItem(historyKey); } catch {}
      }
      closeSheet();
      notice("已清除本机记录");
      render();
      return;
    }
    if (action === "power-pick") { void pick(); return; }
    if (action === "power-read") { void refresh(); return; }
    if (action === "power-login") {
      if (otherBusy()) return;
      openSchoolLogin("", activeSchoolAccount || "");
      return;
    }
    const state = wizard;
    if (!state || !alive(state) || current) return;
    if (action === "power-back-area") { campuses(state); return; }
    if (action === "power-back-build") { buildings(state); return; }
    if (action === "power-back-floor") { floors(state); return; }
    const match = action.match(/^power-(area|build|floor|room)-(\d+)$/);
    if (!match || state.step !== match[1]) return;
    const index = +match[2];
    if (state.step === "area") {
      const area = state.areas.find(row => row.index === index);
      if (area) { state.area = area; buildings(state); }
    } else if (state.step === "build") {
      const build = state.buildings.find(row => row.index === index && row.areaId === state.area.id);
      if (build) void selectBuilding(state,build);
    } else if (state.step === "floor") {
      const floor = state.floors.find(row => row.index === index);
      if (floor) roomsOnFloor(state,floor);
    } else {
      const room = state.floor?.rooms.find(row => row.index === index);
      const localRooms = window.campusSeed?.dormitoryDirectory?.rooms?.[state.area.id + ":" + state.build.id];
      if (!room || (!schoolLinked() && !Array.isArray(localRooms))) return;
      savePickedRoom(state.area, state.build, room, state.floor.floor, true);
    }
  }
  function search(input) {
    if (!wizard || wizard.step !== "room" || !alive(wizard)) return;
    const result = $("dorm-room-results");
    if (result) result.innerHTML = roomRows(wizard,input.value);
  }
  function nativeState() {
    const r = getRoom(), last = r && getReading();
    return {room: r ? [r.areaName,r.buildName,r.roomName].filter(Boolean).join(" · ") : "",
      power:last?.power || "", stamp:last ? localStamp(last.at) : "", busy:!!(current || reading),
      issue:nativeMeter && code ? (code === "login_required" ? "电费会话已过期，请在我的页面重新登录" :
        code === "room_missing" ? "找不到房间，请重新选择宿舍" : code === "busy" ? "正在同步，请稍后重试" :
        last ? "刷新失败，已保留上次读数" : "查询失败，请稍后重试") : issueText, history:r ? getHistory().points.map(({t,p}) => ({at:t,power:String(p)})) : []};
  }
  return {nativeState, card, page, action, search, clear, refresh, bindLocalRoom, washerLocation, hasRoom:() => !!getRoom(), canRefresh:() => !!getRoom() && powerSupported() && schoolLinked(), closePicker:() => { wizard = null; },
    connected:() => { if (code === "login_required") code = ""; }};
})();

function todayHomeworkCard(all) {
  const linked = learningConnected && !!homework;
  const heading = '<div class="today-card-head"><h2>' + icon("tasks") + '学习通待办</h2>' +
    (linked ? '<span class="today-count">' + all.length + '</span>' : '') + '</div>';
  const nearest = [...all].sort((a,b) => Number(b.hot) - Number(a.hot) ||
    (a.endAt ?? Infinity) - (b.endAt ?? Infinity)).slice(0,2);
  const body = !linked ? '<p class="today-mini-empty">登录后查看作业</p>' :
    nearest.length ? '<div class="today-mini-tasks">' + nearest.map(t =>
      '<button class="today-mini-task" data-act="task-' + t.id + '"><strong>' + esc(t.title) +
      '</strong><small class="' + (t.hot ? 'urgent' : '') + '">' + esc(t.hot ? "今天截止" : t.due) +
      '</small></button>').join("") + '</div>' : '<p class="today-mini-empty">暂无待办</p>';
  const footer = !learningConnected ? btn("登录学习通", "sync") : btn("查看全部 " + icon("arrow"), "go-tasks");
  return '<section class="card today-square-card" data-card="homework" aria-label="学习通待办">' + heading + body +
    '<div class="today-mini-footer">' + footer + '</div></section>';
}
