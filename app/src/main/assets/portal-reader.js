(async function readAcademicTimetable() {
  const P = typeof NYNUParsers === "undefined" ? null : NYNUParsers;
  if (!P) return {code: "upstream", error: "解析模块未加载，请更新应用"};
  const origin = ["http://nysyjw.nynu.edu.cn", "https://nysyjw.nynu.edu.cn"].includes(location.origin)
    ? location.origin : "https://vpn.nynu.edu.cn";
  function fail(code, message) {
    throw Object.assign(new Error(message), { code });
  }
  function academicFrame(win) {
    if (win.location.origin !== origin) return null;
    if (win.location.pathname.endsWith("/nysfjw/frame/home/homepage.jsp"))
      return win;
    for (const el of win.document.querySelectorAll("iframe,frame")) {
      try {
        const result = academicFrame(el.contentWindow);
        if (result) return result;
      } catch {}
    }
    return null;
  }
  try {
    if (location.origin !== origin) fail("login_required", "请先登录南阳师范 VPN");
    let frame, termSelect, activated;
    for (let i = 0; i < 100; i++) {
      frame = academicFrame(window);
      termSelect = frame?.document.querySelector("select[name=xnxq]");
      if (termSelect?.selectedOptions[0]?.value) break;
      const termTab = frame?.document.querySelector("#byterm");
      if (termTab && activated !== termTab) {
        activated = termTab;
        termTab.click();
      }
      await new Promise((r) => setTimeout(r, 250));
    }
    if (!termSelect)
      fail("academic_required", "请从学校官方入口打开教务管理系统");
    const term = termSelect.selectedOptions[0];
    const parts = term?.value.match(/^(\d{4})-([01])$/);
    if (!parts) fail("term_unavailable", "教务平台尚未公布学期");
    const today = zhDate();
    const startOfTerm = termStart(today);
    const academicYear = startOfTerm
      ? Number(startOfTerm.slice(0, 4)) -
        (Number(startOfTerm.slice(5, 7)) < 8 ? 1 : 0)
      : null;
    if (
      !startOfTerm ||
      +parts[1] !== academicYear ||
      +parts[2] !== (Number(startOfTerm.slice(5, 7)) < 8 ? 1 : 0)
    )
      fail("term_unavailable", "当前学期缺少对应校历，已保留本机课表");
    const week = semesterWeek(today);
    const url = new URL(
      "../desk/showLessonScheduleInfosV14.action",
      frame.location.href,
    );
    url.searchParams.set("xn", parts[1]);
    url.searchParams.set("xq", parts[2]);
    const abort = new AbortController(),
      timer = setTimeout(() => abort.abort(), 15000);
    let html;
    try {
      const res = await frame.fetch(url.href, {
        method: "POST",
        credentials: "same-origin",
        cache: "no-store",
        redirect: "manual",
        signal: abort.signal,
      });
      if (
        res.status === 401 ||
        res.status === 403 ||
        res.type === "opaqueredirect"
      )
        fail("login_required", "VPN 或教务登录已过期，请重新登录");
      if (!res.ok) fail("upstream", "教务平台暂时未返回课表");
      html = await res.text();
    } finally {
      clearTimeout(timer);
    }
    const doc = new DOMParser().parseFromString(html, "text/html");
    if (doc.querySelector("input[type=password]"))
      fail("login_required", "请重新登录学校 VPN");
    const heading = doc.querySelector("table tr")?.textContent || "";
    if (!heading.includes(term.text.trim()) || !heading.includes("教学安排表"))
      fail("invalid_data", "教务平台返回的页面与所选学期不一致");
    if (window.__nynuDebug) { try { window.__nynuTimetableHtml = html.slice(0, 400000); } catch {} }
    const courses = new Map();
    // The timetable repeats a lesson's full detail under every occupied cell.
    const cells = doc.querySelectorAll(".weeklesson[id^=weekly]");
    if (cells.length !== doc.querySelectorAll("td.have-content").length)
      fail("invalid_data", "部分课表单元格缺少排课明细");
    for (const cell of cells) {
      const at = cell.id.match(/^weekly0([1-7])_(\d+)$/);
      if (!at) fail("invalid_data", "课表单元格格式有变化");
      let record = null;
      function add() {
        if (!record) return;
        if (!record.name || !record.time)
          fail("invalid_data", "教务排课缺少课程名或时间");
        const course = {
          name: record.name,
          ...(record.code ? {code: record.code} : {}),
          room: record.room || "",
          teacher: record.teacher || "",
          ...P.lessonTime(record.time, schoolSlots.length),
        };
        if (
          course.day !== +at[1] ||
          +at[2] < course.start ||
          +at[2] >= course.start + course.length
        )
          fail("invalid_data", "上课时间与官方课表位置不一致");
        const key = JSON.stringify(course);
        if (!courses.has(key))
          courses.set(key, { ...course, ruleWeeks: course.weeks });
      }
      for (const li of cell.querySelectorAll("li")) {
        const b = li.querySelector("b");
        if (!b) continue;
        const value = b.textContent.trim(),
          label = li.textContent.split(/[：:]/, 1)[0].trim();
        if (label === "课程名称") {
          add();
          const named = value.normalize("NFKC").match(/^\[([a-z\d]+)\]\s*(.+)$/i);
          record = named ? {name: named[2], code: named[1]} : {name: value};
        } else if (record && ["课程代码", "课程编号"].includes(label)) record.code = value;
        else if (record && label === "上课时间") record.time = value;
        else if (record && label === "上课地点") record.room = value;
        else if (record && label === "任课教师") record.teacher = value;
      }
      if (!record) fail("invalid_data", "教务课表单元格内缺少课程明细");
      add();
    }
    if (!courses.size)
      fail("empty_schedule", "教务平台未返回有效排课，已保留本机课表");
    const lastWeek = Math.max(
      week,
      ...Array.from(courses.values(), (c) => Math.max(...c.weeks)),
    );
    return {
      source: "nynu-kingosoft",
      version: 2,
      startOfTerm,
      term: parts[1] + "-" + (+parts[2] + 1),
      week,
      slots: schoolSlots,
      covered: Array.from({ length: lastWeek }, (_, i) => i + 1),
      importDate: new Date().toISOString(),
      courses: [...courses.values()].sort(
        (a, b) => a.day - b.day || a.start - b.start,
      ),
    };
  } catch (e) {
    return {
      code: typeof e.code === "string" ? e.code : "upstream",
      error:
        typeof e.code === "string"
          ? e.message
          : "读取教务平台失败，请检查网络后重试",
    };
  }
})();
