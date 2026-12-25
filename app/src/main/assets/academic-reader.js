async function readAcademicData(kind, timetable, expectedAccount = "", readContext = null) {
  const directAcademic = ["http://nysyjw.nynu.edu.cn", "https://nysyjw.nynu.edu.cn"].includes(location.origin);
  const portal = directAcademic ? location.origin : "https://vpn.nynu.edu.cn";
  // 解析规则集中在 parsers.js，本文件只负责找到页面、等它加载完。
  // 调试读取可把解析过的原始页面一并回传，Kotlin 侧写到 files/fixtures/ 供单测使用。
  let fixtureHtml = "";
  function capture(doc) {
    if (!window.__nynuDebug || !doc || !doc.documentElement) return;
    try {
      // 培养方案会连开理论课与实践环节两页，只留真正带数据行的那一份。
      const table = doc.querySelector("table#keywords");
      if (table && table.rows.length < 2 && fixtureHtml) return;
      fixtureHtml = doc.documentElement.outerHTML.slice(0, 400000);
    } catch {}
  }
  function fixtureOut(kind, override) {
    const html = override || fixtureHtml;
    return window.__nynuDebug && html ? {fixture: String(kind) + "\n" + html} : {};
  }

  const P = typeof NYNUParsers === "undefined" ? null : NYNUParsers;
  if (!P) return {code:"upstream", error:"解析模块未加载，请更新应用"};
  const {clean, text, termKey, bodyText, fieldValue, curriculumRows, availableClassrooms, classroomPeriods} = P;
  function frames(win) {
    try {
      if (win.location.origin !== portal) return [];
      return [win, ...Array.from({length: win.length}, (_, i) => win.frames[i]).flatMap(frames)];
    } catch { return []; }
  }
  async function waitFor(get, message, ms = 12000) {
    const until = Date.now() + ms;
    do {
      const value = get();
      if (value) return value;
      await new Promise(resolve => setTimeout(resolve, 200));
    } while (Date.now() < until);
    throw new Error(message);
  }
  async function readReport(frame, submit, ready, message, ms) {
    const before = frame.contentDocument;
    const current = () => {
      const doc = frame.contentDocument;
      return doc && doc !== before && doc.readyState === "complete" && ready(doc);
    };
    let wake, until;
    function onLoad() {
      if (!wake || Date.now() >= until) return;
      if (current()) wake();
    }
    // Form submission can navigate the frame without changing its src.
    frame.addEventListener("load", onLoad);
    try {
      submit();
      until = Date.now() + ms;
      do {
        const value = current();
        if (value) return value;
        let timer;
        await new Promise(resolve => {
          const finish = () => {
            if (wake !== finish) return;
            wake = null;
            clearTimeout(timer);
            resolve();
          };
          wake = finish;
          timer = setTimeout(finish, Math.min(200, Math.max(0, until - Date.now())));
        });
      } while (Date.now() < until);
      throw new Error(message);
    } finally {
      frame.removeEventListener("load", onLoad);
    }
  }
  async function openMenu(label, path) {
    const button = await waitFor(() => {
      const items = frames(window).flatMap(w => [...w.document.querySelectorAll(".left-menu .menu-item")]);
      return items.find(item => text(item) === label && item.getClientRects().length);
    }, "教务平台未显示「" + label + "」");
    button.click();
    return waitFor(() => frames(window).find(w => w.location.pathname.endsWith(path)),
      "教务平台未加载「" + label + "」");
  }
  function academicPrefix() {
    if (directAcademic) return "/nysfjw/";
    const jw = frames(window).find(w => { try { return w.document.querySelector(".left-menu .menu-item"); } catch { return false; } });
    if (!jw) return "";
    const match = jw.location.pathname.match(/^\/http\/[0-9a-f]+\//);
    return (match ? match[0] : jw.location.pathname.replace(/frame\/.*$/, "")) + "nysfjw/";
  }

  const academicHeaderSelector = "footer .header-user label, .header-user";
  const academicFrameSelector = "iframe, frame";
  const academicHeaderMatch = el => text(el).match(/^\[([\da-z-]+)\]\s*([^\r\n]*)/i);

  function scanAcademicHeader(win = window, visit = () => {}) {
    try {
      const doc = win.document;
      visit(doc);
      const hit = [...doc.querySelectorAll(academicHeaderSelector)].map(academicHeaderMatch).find(Boolean);
      if (hit) return hit;
      for (let i = 0; i < win.length; i++) {
        const nested = scanAcademicHeader(win.frames[i], visit);
        if (nested) return nested;
      }
    } catch {}
    return null;
  }

  async function waitForAcademicHeader() {
    const until = Date.now() + 6000;
    const documents = [];
    const initial = scanAcademicHeader(window, doc => documents.push(doc));
    if (initial) return initial;

    const listeners = new Map();
    let timer, wakeDelay, done = false;
    const waiting = () => !done && Date.now() < until;

    function wake() {
      if (!wakeDelay || !waiting()) return;
      // Recheck the live tree in its original order, even if a detached frame fired.
      const header = scanAcademicHeader();
      if (header) {
        const resolve = wakeDelay;
        wakeDelay = null;
        resolve(header);
      }
    }
    function checkFrame(frame) {
      if (waiting() && frame.isConnected && scanAcademicHeader(frame.contentWindow, watch)) wake();
    }
    function hasHeader(node) {
      return (node.matches?.(academicHeaderSelector) && academicHeaderMatch(node)) ||
        [...node.querySelectorAll(academicHeaderSelector)].some(academicHeaderMatch);
    }
    function watch(doc) {
      if (!waiting() || listeners.has(doc)) return;
      let observer;
      const onReady = event => {
        if (!waiting()) return;
        if (event.type === "DOMContentLoaded") {
          if (hasHeader(doc)) wake();
        } else if (event.target.matches?.(academicFrameSelector)) checkFrame(event.target);
      };
      listeners.set(doc, () => {
        doc.removeEventListener("DOMContentLoaded", onReady);
        doc.removeEventListener("load", onReady, true);
        observer?.disconnect();
      });
      doc.addEventListener("DOMContentLoaded", onReady);
      doc.addEventListener("load", onReady, true);
      const Observer = doc.defaultView?.MutationObserver;
      if (!Observer) return;
      try {
        observer = new Observer(records => {
          if (!waiting()) return;
          // Ignore unrelated churn. Only look at changed header content or newly added subtrees.
          for (const record of records) {
            const target = record.target.nodeType === 1 ? record.target : record.target.parentElement;
            const header = target?.closest(".header-user");
            if (header && hasHeader(header)) wake();
            for (const node of record.addedNodes) {
              if (node.nodeType !== 1) continue;
              if (hasHeader(node)) wake();
              if (node.matches(academicFrameSelector)) checkFrame(node);
              for (const frame of node.querySelectorAll(academicFrameSelector)) checkFrame(frame);
            }
            if (done) return;
          }
        });
        observer.observe(doc, {subtree:true, childList:true, characterData:true,
          attributes:true, attributeFilter:["class"]});
      } catch {
        observer?.disconnect();
        observer = null;
      }
    }
    try {
      documents.forEach(watch);
      for (let remaining; (remaining = until - Date.now()) > 0;) {
        const eventHeader = await new Promise(resolve => {
          wakeDelay = resolve;
          timer = setTimeout(resolve, Math.min(200, remaining));
        });
        wakeDelay = null;
        clearTimeout(timer);
        if (eventHeader) return eventHeader;
        if (!waiting()) break;
        const header = scanAcademicHeader(window, watch);
        if (header) return header;
      }
      return null;
    } finally {
      done = true;
      clearTimeout(timer);
      for (const remove of listeners.values()) remove();
    }
  }

  function academicExpiredText() {
    let expiredText = bodyText(document);
    for (const win of frames(window)) {
      try { expiredText += bodyText(win.document); } catch {}
    }
    return expiredText;
  }

  // KINGOSOFT pages are GBK, even when requested directly.
  async function academicPage(relative, payload = null, timeout = payload ? 12000 : 4500) {
    const base = academicPrefix();
    if (!base) return null;
    const buffer = await new Promise(resolve => {
      const request = new XMLHttpRequest();
      request.open(payload ? "POST" : "GET", base + relative);
      request.responseType = "arraybuffer";
      request.timeout = timeout;
      request.onload = () => resolve(request.status === 200 ? request.response : null);
      request.onerror = request.ontimeout = request.onabort = () => resolve(null);
      if (payload) request.setRequestHeader("Content-Type", "application/x-www-form-urlencoded");
      request.send(payload?.toString() ?? null);
    });
    if (!buffer) return null;
    let html;
    try { html = new TextDecoder("gbk").decode(buffer); }
    catch { html = new TextDecoder("utf-8").decode(buffer); }
    return new DOMParser().parseFromString(html, "text/html");
  }

  async function readIdentityDirect(account) {
    const doc = await academicPage("student/stu.xsxj.xjda.jbxx.html?menucode=S10101");
    if (!doc) return null;
    const name = fieldValue(doc, "姓名");
    const college = fieldValue(doc, "院\\(系\\)/部") || fieldValue(doc, "学院");
    const major = fieldValue(doc, "专业");
    const klass = fieldValue(doc, "班级");
    if (kind === "identity-verified") {
      const actual = fieldValue(doc, "学号");
      return actual ? {schoolAccount:actual, schoolName:name || ""} : null;
    }
    if (!name && !college) return null;
    return {schoolAccount: account, schoolName: name || college, college, major, klass};
  }

  function matchCourses(timetable, plan) {
    const digits = {一:"1", 二:"2", 三:"3", 四:"4", 五:"5", 六:"6"};
    const nameKey = (name) => clean(name)
      .replace(/^(大学英语|大学日语)\(?([一二三四五六1-6])\)?$/, (_, language, n) => language + (digits[n] || n));
    const classes = new Map();
    for (const row of timetable.courses) {
      const code = row.code?.toLowerCase() || "";
      const key = code || nameKey(row.name);
      classes.set(key, {code, name: row.name});
    }
    const exams = new Map(), matchesByCourse = [], pending = new Set();
    for (const row of classes.values()) {
      const list = plan.filter(item => row.code ? item.code === row.code : nameKey(item.name) === nameKey(row.name));
      const matches = new Map(list.map(item => [item.code + "/" + item.method, item]));
      const item = matches.size === 1 ? matches.values().next().value : null;
      if (item) matchesByCourse.push({...item, timetableName: row.name});
      if (item?.method === "考试") exams.set(item.code, item);
      else if (!["考查", "考察"].includes(item?.method)) pending.add(row.name);
    }
    return {exams: [...exams.values()], matches: matchesByCourse, pending: [...pending]};
  }
  async function curriculumTable(page, allowEmpty = false) {
    return waitFor(() => frames(page).map(w => w.document.querySelector("table#keywords"))
      .find(t => t && t.rows.length >= (allowEmpty ? 1 : 2) && t.ownerDocument.readyState === "complete"),
      "培养方案未返回课程");
  }
  async function readPlan(currentTerm) {
    const page = await openMenu("培养方案", "/student/pyfa.llkc.html");
    const table = await curriculumTable(page);
    if (!page.document.querySelector("#rzx:checked")) throw new Error("培养方案未选中主修");
    const plan = curriculumRows(table).filter(item => item.term === currentTerm).map(({term, ...item}) => item);
    if (!plan.length) throw new Error("培养方案未返回本学期课程");
    return plan;
  }
  async function curriculumTab(label, path) {
    const tab = await waitFor(() => frames(window).flatMap(w => [...w.document.querySelectorAll("#serviceTab a")])
      .find(item => text(item) === label), "教务平台未显示「" + label + "」");
    const previous = frames(window).find(w => w.location.pathname.endsWith(path))?.document;
    tab.click();
    return waitFor(() => frames(window).find(w => w.location.pathname.endsWith(path) &&
      w.document !== previous && w.document.readyState === "complete"), "培养方案页面未加载");
  }
  async function selectCurriculum(page, year, own) {
    const doc = page.document;
    const input = await waitFor(() => doc.querySelector("#rzx:checked") && doc.querySelector("#nj_"),
      "培养方案筛选项未加载");
    const original = +(input.value || input.textContent);
    if (!Number.isSafeInteger(original) || year >= original || original - year > 6) throw new Error("无法切换到大四年级");
    const down = doc.querySelector("#btnsmartdown");
    if (down) {
      for (let n = original; n > year; n--) down.click();
    } else {
      input.value = String(year);
      input.dispatchEvent(new page.Event("input", {bubbles:true}));
      input.dispatchEvent(new page.Event("change", {bubbles:true}));
    }
    if (+(input.value || input.textContent) !== year) throw new Error("教务年级切换未生效");
    const set = async (selector, expected) => {
      const {control, option} = await waitFor(() => {
        const control = doc.querySelector(selector);
        const options = [...control?.options || []];
        const code = text(expected).match(/^\[([^\]]+)\]/)?.[1];
        const matching = options.filter(item => code
          ? text(item).match(/^\[([^\]]+)\]/)?.[1] === code
          : clean(text(item)) === clean(text(expected)));
        return matching.length === 1 && {control, option:matching[0]};
      }, "该年级未提供对应" + (selector === "#sel_yxb" ? "学院" : selector === "#sel_zy" ? "专业" : "方向") + "的培养方案", 4000);
      control.value = option.value;
      control.dispatchEvent(new page.Event("change", {bubbles:true}));
    };
    await set("#sel_yxb", own.department);
    await set("#sel_zy", own.majorOption);
    if (own.direction) await set("#sel_zyfx", own.direction);
    return queryCurriculum(page);
  }
  function curriculumPayload(form, practice, account) {
    if (!form) return null;
    const tableId = practice ? "2509" : "2508";
    const action = new URL(form.getAttribute("action") || "", form.ownerDocument.location.href);
    if (!action.pathname.endsWith("/taglib/DataTable.jsp") || action.searchParams.get("tableId") !== tableId) {
      return null;
    }
    const data = new FormData(form);
    const owner = String(data.get("xh") || "");
    if (owner && owner !== account) return null;
    const semesterNames = {"第一学期":"%B5%DA%D2%BB%D1%A7%C6%DA", "第二学期":"%B5%DA%B6%FE%D1%A7%C6%DA"};
    const semester = semesterNames[data.get("_xq")];
    if (!semester || !data.get("nj") || !data.get("zydm") || data.get("initQry") !== "0") return null;
    data.delete("_xq");
    if ([...data].some(([, value]) => typeof value !== "string" || /[^\x20-\x7e]/.test(value))) return null;
    return {path:"taglib/DataTable.jsp?tableId=" + tableId, body:new URLSearchParams(data) + "&_xq=" + semester};
  }
  async function queryCurriculum(page, snapshot = null, practice = false, account = "") {
    const doc = page.document;
    const report = doc.querySelector("#frmReport");
    const button = doc.querySelector("#btnQry");
    if (!report?.contentDocument || !button) throw new Error("教务检索按钮不可用");
    // A table from another frame is not a snapshot of this form's report.
    const snapshotDocument = report.contentDocument;
    const direct = snapshot?.ownerDocument === snapshotDocument && curriculumPayload(button.form, practice, account);
    if (direct) {
      const rowCount = snapshot.rows.length;
      const reply = await academicPage(direct.path, direct.body);
      const noReply = "学校尚未返回培养方案，请稍后重试";
      if (!reply || page.document !== doc || doc.querySelector("#frmReport") !== report ||
          report.contentDocument !== snapshotDocument || doc.querySelector("#btnQry") !== button ||
          curriculumPayload(button.form, practice, account)?.body !== direct.body) {
        throw new Error(noReply);
      }
      const table = reply.querySelector("#keywords");
      // An expired-session page can arrive with HTTP 200. Do not submit another request in that case.
      if (reply.querySelector("input[type=password]") ||
          (!table && /会话(?:已|已经)?过期|请重新登录|登录超时|未登录/.test(bodyText(reply)))) {
        throw new Error(noReply);
      }
      capture(reply);
      if (table?.rows.length === rowCount) {
        try {
          const rows = curriculumRows(table, practice);
          if (rows.length || practice) return rows;
        } catch { /* Use the official form once for an incompatible report. */ }
      }
    }
    const table = await readReport(report, () => button.click(), doc => doc.querySelector("#keywords"),
      "检索未返回培养方案，请稍后重试", 12000);
    return curriculumRows(table, practice);
  }
  async function readCurriculum(account) {
    const current = termKey(document.body.innerText);
    const theory = await openMenu("培养方案", "/student/pyfa.llkc.html");
    const theoryTable = await curriculumTable(theory);
    const field = key => theory.document.querySelector(key);
    await waitFor(() => field("#rzx:checked") && field("#sel_zy")?.value,
      "培养方案未加载本人的主修专业");
    const own = {
      year: +(field("#nj_")?.value || field("#nj_")?.textContent),
      department: field("#sel_yxb")?.selectedOptions[0],
      majorOption: field("#sel_zy")?.selectedOptions[0],
      major: text(field("#sel_zy")?.selectedOptions[0]).replace(/^\[[^\]]+\]\s*/, ""),
      // Kotlin parsePlan owns prefix stripping, length limits and placeholder filtering.
      direction: field("#sel_zyfx")?.value ? field("#sel_zyfx").selectedOptions[0] : null,
    };
    if (!Number.isInteger(own.year) || own.year < 2000 || own.year > 2100 || !own.department || !own.majorOption || !own.major)
      throw new Error("教务平台未确认当前年级和专业");
    const courses = await queryCurriculum(theory, theoryTable, false, account);
    if (!courses.length || !courses.some(row => +row.term.slice(0, 4) === own.year)) throw new Error("未读取到本人的培养方案");
    let practiceIssue = "";
    try {
      const practice = await curriculumTab("实践环节", "/student/pyfa.sjhj.html");
      const previous = await curriculumTable(practice, true);
      courses.push(...await queryCurriculum(practice, previous, true, account));
    } catch (error) { practiceIssue = error.message; }
    const seniorYear = +current.slice(0, 4) - 3;
    let senior = [], reference = [], seniorIssue = "";
    if (seniorYear === own.year) {
      senior = courses.filter(row => +row.term.slice(0, 4) === seniorYear + 3);
    } else if (seniorYear >= 2000 && seniorYear < own.year) {
      try {
        const page = await curriculumTab("理论课程", "/student/pyfa.llkc.html");
        const all = await selectCurriculum(page, seniorYear, own);
        if (!all.some(row => +row.term.slice(0, 4) === seniorYear)) throw new Error("返回的培养方案年级无法确认");
        reference = all;
        senior = reference.filter(row => +row.term.slice(0, 4) === seniorYear + 3);
        if (!senior.length) throw new Error("该年级未返回大四课程");
      } catch (error) { seniorIssue = error.message; }
    } else seniorIssue = "暂无法确认同专业大四年级";
    const currentTerm = /^20[0-9]{2}-[12]$/.test(current) ? current : "";
    return {curriculum:{year:own.year, major:own.major, direction:own.direction ? text(own.direction) : "", currentTerm, courses,
      practiceIssue, seniorYear, senior, reference, seniorIssue}};
  }
  async function readGrades(account) {
    const page = await openMenu("学业成绩", "/student/xscj.stuckcj.jsp");
    const options = {sjxz1:true, zxC:true, yxcj:true, xwtg:false, fxC:false, wzC:false};
    const doc = await waitFor(() => Object.keys(options).every(id => page.document.getElementById(id)) && page.document,
      "教务成绩查询选项未加载");
    for (const [id, checked] of Object.entries(options)) {
      const field = doc.getElementById(id);
      if (!field) throw new Error("教务成绩查询选项有变化");
      if (field.checked !== checked) field.click();
      if (field.checked !== checked) throw new Error("无法应用教务成绩查询选项");
    }
    const report = doc.querySelector("#frmReport"), query = doc.querySelector("#btnQry");
    if (!report || !query) throw new Error("教务成绩查询界面未加载");
    const result = await readReport(report, () => query.click(),
      frame => frame.location.pathname.endsWith("/student/xscj.stuckcj_data.jsp") && frame,
      "教务成绩单未加载完成", 20000);
    capture(result);
    const admission = bodyText(result).match(/入学(?:日期|时间|年份|学年)\s*[：:]\s*(\d{4})/);
    return {grades: P.gradeReport(result, account), ...(admission ? {admissionYear: +admission[1]} : {})};
  }

  function classroomTerm(query) {
    const term = /^(20\d{2}),([01])$/.exec(query.term);
    if (!term || !classroomCode(query.campus) ||
        (query.building && !classroomCode(query.building)) || (query.type && !classroomCode(query.type))) {
      throw new Error("请选择有效的学期、校区和教学楼");
    }
    return {xnxq:query.term, xn:term[1], xn1:"", _xq:"", xq_m:term[2]};
  }

  function classroomCode(value) {
    return typeof value === "string" && /^[A-Za-z0-9_-]{1,24}$/.test(value);
  }

  async function searchClassroomsByTime(query, nativeCells = false) {
    const term = classroomTerm(query);
    if (!/^[1-7]$/.test(query.day) || !/^(?:[1-9]|1[0-2])$/.test(query.from) ||
        !/^(?:[1-9]|1[0-2])$/.test(query.to) || Number(query.from) > Number(query.to)) {
      throw new Error("请选择有效的星期和起止节次");
    }
    const from = Number(query.from);
    const periods = Array.from({length:Number(query.to) - from + 1}, (_, i) => from + i).join(",");
    // Same read-only query fields as the school's SB11 form. The optional
    // capacity, parity and weekday-only filters are left unchecked.
    const payload = new URLSearchParams({
      ...term,
      selXQ:query.campus, sel_lf:query.building || "", selJSLX:query.type || "",
      txtZC:query.week, seldsz:"", selZ:query.day, selZ2:query.day,
      hidDJ:periods, selDJ:periods, hidJS:"", hidMIN:"1", hidMAX:"100",
      hidselZ:"1", txtXJXL:"1-2", chkBHSZWLYDJS:"on", menucode_current:"SB11",
    });
    const doc = await academicPage("kbbp/dykb.fzcjcckkxjsi_data.jsp", payload);
    capture(doc);
    if (!doc) throw new Error("学校尚未返回空教室查询结果");
    return nativeCells ? P.availableClassroomCells(doc) : availableClassrooms(doc);
  }

  async function searchClassroomPeriods(query) {
    const term = classroomTerm(query);
    if (!classroomCode(query.building) || typeof query.room !== "string" ||
        !/^[\p{L}\p{N}_-]{1,24}$/u.test(query.room) ||
        !/^(?:[1-9]|[12]\d|30)$/.test(query.termWeeks)) {
      throw new Error("请重新选择教学楼与教室");
    }
    if (!classroomCode(query.room)) {
      // The legacy form submits non-ASCII room codes using the school's page encoding.
      return submitClassroomForm(query);
    }
    const payload = new URLSearchParams({
      ...term, xqskzs:query.termWeeks, jslx:"", selXQ:query.campus, selLF:query.building,
      selJSI:query.room, selJSLX:"", txtZC:query.week, lyjc:"1", rad_jc:"1", menucode_current:"SB12",
    });
    // The legacy form includes its hidden print-button value in GBK.
    const doc = await academicPage("kbbp/dykb.fjsickkxzcjc_data.jsp", payload + "&btnSave=%B4%F2%D3%A1", 16000);
    capture(doc);
    if (!doc) throw new Error("学校尚未返回教室节次");
    return classroomPeriods(doc);
  }

  async function readChangedClassroomOptions(page, fieldId, choose, options) {
    const doc = page.document;
    const field = doc.getElementById(fieldId);
    if (!field) throw new Error("学校筛选项未加载");
    const previous = JSON.stringify(options(fieldId));
    const xhr = page.XMLHttpRequest.prototype;
    const send = xhr.send;
    const pending = new Set();
    let failed = false, changed = false;
    let lastActivity = Date.now();
    const observer = new page.MutationObserver(records => {
      if (doc.getElementById(fieldId) !== field ||
          records.some(record => field.contains(record.target))) {
        changed = true;
        lastActivity = Date.now();
      }
    });
    observer.observe(field.parentNode, {childList:true, characterData:true, subtree:true});
    xhr.send = function (...args) {
      pending.add(this);
      this.addEventListener("loadend", () => {
        pending.delete(this);
        if (this.status < 200 || this.status >= 400) failed = true;
        lastActivity = Date.now();
      }, {once:true});
      try { return send.apply(this, args); }
      catch (error) { pending.delete(this); failed = true; throw error; }
    };
    try {
      choose();
      return await waitFor(() => {
        if (pending.size || Date.now() - lastActivity < 450) return null;
        if (failed) throw new Error("筛选项请求未完成");
        const current = options(fieldId);
        return changed || JSON.stringify(current) !== previous ? current : null;
      }, "学校未返回更新后的筛选项", 4000);
    } finally {
      xhr.send = send;
      observer.disconnect();
      for (const request of pending) request.abort();
    }
  }

  async function readClassrooms(query, nativeCells = false) {
    if (!["time", "room"].includes(query?.mode) || query.op !== "search") throw new Error("空教室仅支持查询");
    classroomTerm(query);
    if (!/^(?:[1-9]|[12]\d|30)$/.test(query.week)) throw new Error("请选择有效周次");
    if (query.verifySelection === true) return submitClassroomForm(query, nativeCells);
    return query.mode === "room" ? searchClassroomPeriods(query) : searchClassroomsByTime(query, nativeCells);
  }

  // Validate only the selected term/campus/room when necessary. Never collect or persist a directory.
  async function submitClassroomForm(query, nativeCells = false) {
    const byRoom = query.mode === "room";
    const stem = byRoom ? "dykb.fjsickkxzcjc" : "dykb.fzcjcckkxjsi";
    const base = academicPrefix();
    if (!base) throw new Error("教务查询入口未加载");
    const frame = document.createElement("iframe");
    frame.style.cssText = "position:absolute;left:-2000px;width:1200px;height:800px;border:0";
    frame.setAttribute("aria-hidden", "true");
    frame.src = base + "kbbp/" + stem + ".html?menucode=" + (byRoom ? "SB12" : "SB11");
    document.body.append(frame);
    try {
      const doc = await waitFor(() => {
        const loaded = frame.contentDocument;
        const term = loaded?.getElementById("xnxq");
        const campus = loaded?.getElementById("selXQ");
        return loaded?.readyState === "complete" && loaded.getElementById("btnQry") &&
          term?.options.length && [...(campus?.options || [])].some(o => o.value) && loaded;
      }, "学校空教室查询页面未加载");
      const get = id => doc.getElementById(id);
      const options = id => [...(get(id)?.options || [])].filter(o => o.value && text(o))
        .map(o => [o.value, text(o)]);
      function select(id, value, label, dispatchUnchanged = false) {
        const control = get(id);
        if (!control || typeof value !== "string" || ![...control.options].some(o => o.value === value)) {
          throw new Error("学校系统没有所选" + label + "，请重新选择");
        }
        if (control.value === value && !dispatchUnchanged) return;
        control.value = value;
        control.dispatchEvent(new frame.contentWindow.Event("change", {bubbles:true}));
      }
      const buildingId = byRoom ? "selLF" : "sel_lf";
      const page = frame.contentWindow;
      if (query.term && query.term !== get("xnxq").value) {
        select("xnxq", query.term, "学期");
        await new Promise(resolve => setTimeout(resolve, 700));
      }
      await waitFor(() => get(buildingId), "学校未返回教学楼筛选项");
      if (query.campus !== get("selXQ").value) {
        await readChangedClassroomOptions(page, buildingId, () => select("selXQ", query.campus, "校区"), options);
      }
      if (get("xnxq").value !== query.term || get("selXQ").value !== query.campus) {
        throw new Error("学校未确认所选学期或校区");
      }
      const check = (id, value, label) => {
        if (value && !options(id).some(([code, name]) => code === value && (!label || clean(name) === clean(label)))) {
          throw new Error("该学期没有匹配的校区、教学楼或教室选项");
        }
      };
      await waitFor(() => options(buildingId).length, "学校未返回该校区的教学楼", 4000);
      check(buildingId, query.building, query.buildingLabel);
      if (!byRoom) {
        check("selJSLX", query.type, query.typeLabel);
        return await searchClassroomsByTime(query, nativeCells);
      }
      if (get(buildingId).value !== query.building || !options("selJSI").length) {
        await readChangedClassroomOptions(page, "selJSI",
          () => select(buildingId, query.building, "教学楼", true), options);
      }
      check("selJSI", query.room, query.roomLabel);
      select("selJSI", query.room, "教室");
      get("txtZC").value = query.week;
      if (get("lyjc")) get("lyjc").checked = true;
      const report = get("frmReport");
      if (!report) throw new Error("学校空教室结果框未加载");
      const result = await readReport(report, () => get("btnQry").click(),
        doc => doc.location.pathname.endsWith("/" + stem + "_data.jsp") && doc,
        "学校尚未返回教室节次", 16000);
      return classroomPeriods(result);
    } finally {
      frame.remove();
    }
  }

  try {
    if (location.origin !== portal) return {code:"login_required", error:"请重新登录学校账号"};
    // 页头的「[学号] 姓名」只在部分入口渲染：走 WebVPN 时顶层是门户壳，标签可能在帧里甚至没有。
    // 依次看顶层文档和每个同源帧；都没有就先用调用方给的账号，让成绩单/课表自己核对学号。
    const hasSharedDocument = readContext?.headerDocument === document;
    const header = hasSharedDocument ? scanAcademicHeader() : await waitForAcademicHeader();
    if (!hasSharedDocument && header && readContext) readContext.headerDocument = document;
    const expiredText = academicExpiredText();
    if (/会话(?:已|已经)?过期|请重新登录|登录超时|未登录/.test(expiredText) ||
        document.querySelector("input[type=password]")) {
      return {code:"login_required", error:"教务会话已过期，请重新登录校园账号"};
    }
    const [, headerAccount = "", rawName = ""] = header || [];
    if (headerAccount && expectedAccount && headerAccount.toLowerCase() !== expectedAccount.toLowerCase())
      return {code:"login_required", error:"教务平台仍登录着另一学校账号"};
    if (!header) {
      // 主判据：青果把登录页/过期提示渲染出来（label 为空本身不可靠，正常态未知）。
      console.log("nynu-reader no header, falling back to the saved account");
    }
    const account = headerAccount || expectedAccount || "";
    if (!account) return {code:"login_required", error:"请重新登录校园账号"};
    const schoolName = String(rawName).trim();
    const identity = {schoolAccount: account,
      schoolName: /^[\p{L}\p{M}][\p{L}\p{M} .·•’'-]{0,59}$/u.test(schoolName) ? schoolName : ""};
    // A caller-supplied ID alone cannot establish ownership of a native snapshot.
    if (kind === "identity-verified") {
      if (headerAccount) return identity;
      const direct = await readIdentityDirect(account).catch(() => null);
      if (!direct || direct.schoolAccount.toLowerCase() !== expectedAccount.toLowerCase())
        return {code:"login_required", error:"无法核对教务账号，请重新登录"};
      if (readContext) readContext.headerDocument = document;
      return direct;
    }
    if (kind === "identity-basic") return identity;
    if (kind === "identity") {
      try {
        const direct = await readIdentityDirect(account);
        if (direct) return {...identity, ...direct};
      } catch {}
      return identity;
    }
    if (kind === "classroom" || kind === "classroom-native")
      return {...identity, classroom:await readClassrooms(timetable, kind === "classroom-native"), ...fixtureOut("classroom")};
    if (kind === "curriculum") return {...identity, synced:Date.now(), ...await readCurriculum(account), ...fixtureOut("pyfa")};
    if (kind === "grades") {
      const currentTerm = termKey(document.body.innerText);
      const report = await readGrades(account);
      console.log("nynu-reader grades=" + ((report.grades || []).length) + " term=" + currentTerm);
      return {...identity, currentTerm, synced: Date.now(), ...report, ...fixtureOut("grades")};
    }
    const term = timetable.term;
    try {
      const plan = await readPlan(term);
      if (kind === "account-native") return {...identity, assessmentSource:{term,plan}};
      return {...identity, assessment: {term, ...matchCourses(timetable, plan)}, ...fixtureOut("timetable", window.__nynuTimetableHtml)};
    } catch (error) {
      return {...identity, assessmentError: error.message || "暂时无法读取培养方案"};
    }
  } catch (error) {
    return {code:"upstream", error: error.message || "暂时无法读取教务数据"};
  }
}
