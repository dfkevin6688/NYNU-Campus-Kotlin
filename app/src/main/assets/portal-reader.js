async function readAcademicTimetable(calendar) {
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
  async function waitForTerm() {
    const until = Date.now() + 25000;
    const activated = new WeakSet();
    const termSelect = doc => doc?.querySelector("select[name=xnxq]");
    const matchesCalendar = doc => calendar?.portalTerm &&
      termSelect(doc)?.selectedOptions[0]?.value === calendar.portalTerm;
    let observed, observer, wake;
    try {
      for (;;) {
        const frame = academicFrame(window);
        const doc = frame?.document;
        const select = termSelect(doc);
        if (select?.selectedOptions[0]?.value || Date.now() >= until)
          return { frame, select };
        // Limit notifications to the select's section once that section exists.
        const target = select?.parentNode || doc;
        if (target !== observed) {
          observer?.disconnect();
          observer = null;
          observed = target;
          if (target && calendar?.portalTerm && typeof MutationObserver === "function") {
            observer = new MutationObserver(() => {
              if (observed === target && wake && matchesCalendar(doc)) wake();
            });
            observer.observe(target, {
              subtree: true, childList: true, attributes: true, attributeFilter: ["name", "value", "selected"],
            });
          }
        }
        const tab = doc?.querySelector("#byterm");
        if (tab && !activated.has(tab)) {
          activated.add(tab);
          tab.click();
          // A synchronous update can finish before the observer delivers its first batch.
          if (matchesCalendar(doc)) continue;
        }
        await new Promise(resolve => {
          let timer;
          const finish = () => {
            if (wake !== finish) return;
            wake = null;
            clearTimeout(timer);
            resolve();
          };
          wake = finish;
          timer = setTimeout(finish, Math.min(250, Math.max(0, until - Date.now())));
        });
      }
    } finally {
      observer?.disconnect();
    }
  }
  try {
    if (location.origin !== origin) fail("login_required", "请先登录南阳师范 VPN");
    const { frame, select } = await waitForTerm();
    if (!select || frame.document !== select.ownerDocument)
      fail("academic_required", "请从学校官方入口打开教务管理系统");
    const term = select.selectedOptions[0];
    const parts = term?.value.match(/^(\d{4})-([01])$/);
    if (!parts) fail("term_unavailable", "教务平台尚未公布学期");
    if (!calendar || term.value !== calendar.portalTerm)
      fail("term_unavailable", "当前学期缺少对应校历，已保留本机课表");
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
    return {
      term: calendar.term,
      occupiedCells: doc.querySelectorAll("td.have-content").length,
      cells: Array.from(doc.querySelectorAll(".weeklesson[id^=weekly]"), cell => [
        cell.id,
        Array.from(cell.querySelectorAll("li")).flatMap(line => {
          const value = line.querySelector("b");
          return value ? [[line.textContent.split(/[：:]/, 1)[0], value.textContent]] : [];
        }),
      ]),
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
}
