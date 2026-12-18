(() => {
  if (location.origin !== "https://notice.chaoxing.com" || location.pathname !== "/pc/notice/myNotice") return null;
  const list = document.getElementById("datas");
  if (!list) return null;
  const rows = [...list.querySelectorAll("li.dataBody_item[id^='notice_']")].slice(0, 20);
  if (!rows.length && !/暂无(?:通知|消息|数据)|没有(?:通知|消息|数据)/.test(document.body?.innerText || "")) return null;
  if (rows.some(row => !row.querySelector("a.notice_title"))) return null;

  const safeHref = value => {
    if (!value) return "";
    try {
      const url = new URL(value, location.href);
      return url.protocol === "https:" && url.hostname.endsWith(".chaoxing.com") &&
        !url.username && !url.password && (url.port === "" || url.port === "443") ? url.href : "";
    } catch { return ""; }
  };
  const idsFrom = text => {
    let decoded = String(text || "");
    try { decoded = decodeURIComponent(decoded); } catch {}
    const pick = keys => {
      for (const key of keys) {
        const match = decoded.match(new RegExp("(?:[?&]|['\\\"])" + key + "=([0-9]{1,20})", "i"));
        if (match) return match[1];
      }
      return "";
    };
    return {
      courseId: pick(["courseId", "courseid", "course_id"]),
      classId: pick(["classId", "classid", "clazzid", "class_id"]),
      workId: pick(["workId", "workid", "work_id"])
    };
  };

  const noticeFields = [];
  for (const row of rows) {
    const id = row.id.slice(7);
    if (!/^[a-f0-9]{32}$/i.test(id)) continue;
    const link = row.querySelector("a.notice_title");
    const title = link.textContent.trim();
    if (!title) continue;
    const href = safeHref(link.getAttribute("href") || "");
    const onclick = link.getAttribute("onclick") || "";
    const ids = idsFrom([link.getAttribute("href") || "", onclick].join(" "));
    if (title.length > 6000) return null;
    noticeFields.push({
      id, title, courseId:ids.courseId, classId:ids.classId, workId:ids.workId, href,
      time: row.querySelector(".time, .notice_time, .dataBody_item_time")?.textContent.trim() || ""
    });
  }
  return {noticeFields};
})()
