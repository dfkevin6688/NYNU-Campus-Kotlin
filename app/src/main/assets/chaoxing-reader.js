// Read list pages only. The caller navigates to official links and owns the course queue.
(previousPage => {
  const host = location.hostname, path = location.pathname.replace(/\/$/, "");
  const official = value => {
    try {
      const url = new URL(value, location.href);
      return url.protocol === "https:" && url.hostname.endsWith(".chaoxing.com") &&
        !url.username && !url.password && !url.port ? url : null;
    } catch { return null; }
  };
  const frameAt = suffix => [...document.querySelectorAll("iframe")]
    .map(frame => official(frame.src))
    .find(url => url?.pathname.replace(/\/$/, "").endsWith(suffix))?.href;
  if (location.protocol!=="https:" || !host.endsWith(".chaoxing.com")) return {error:"学习通页面地址异常"};
  if (/^passport\d*\.chaoxing\.com$/.test(host) ||
      /^(请先登录|登录超时[，,]请重新登录)[！!。]?$/.test(document.body?.innerText.trim() || "")) return {login:true};
  if (host === "i.chaoxing.com" && path === "/base") {
    const courses = frameAt("/visit/interaction");
    return courses ? {open:courses} : {};
  }
  if(path.endsWith("/visit/interaction")){
    const courseFields=[];
    for(const c of document.querySelectorAll("li.course")){
      if(!c.getClientRects().length)continue;
      const text=c.innerText;
      if(text.includes("课程已结束"))continue;
      const link=c.querySelector('a[href*="stucoursemiddle"]');
      const url=link && official(link.href)?.href;
      const name=c.querySelector(".course-name")?.textContent.trim();
      if(!name||!url)return {courseFields:null};
      const starts=text.match(/开课时间[：:]\s*(\d{4}-\d{2}-\d{2})/)?.[1];
      courseFields.push(starts ? [name,url,starts] : [name,url]);
    }
    if(courseFields.length || /暂无课程|还没有课程/.test(document.body.innerText)) return {courseFields};
    return {};
  }
  if(path.endsWith("/mycourse/stu") || path.endsWith("/visit/stucoursemiddle")){
    const list = frameAt("/work/list");
    if (list) return {open:list};
    // Follow an actual link exposed by the official course page, never a constructed address.
    const links = [...document.querySelectorAll("a[href]")];
    const direct = links.map(a => official(a.href)).find(u => u?.pathname.replace(/\/$/, "").endsWith("/work/list"));
    if (direct) return {open:direct.href};
    const menu = document.querySelector('li[dataname=zy] a, a[dataname=zy]') ||
      links.find(a => /^(?:作业|课程作业)$/.test(a.textContent.trim()));
    if (menu) {
      // Retry the click when navigation did not start (slow hydration or a lost first handler).
      const now = Date.now();
      if (!window.__nynuClickedWorkAt || now - window.__nynuClickedWorkAt > 1200) {
        window.__nynuClickedWorkAt = now;
        menu.click();
      }
    }
    return {waiting:"entry"};
  }
  if(path.endsWith("/work/list")){
    const index=Number(document.querySelector("#page .xl-active")?.textContent.trim()||1);
    if (!Number.isSafeInteger(index) || index < 1) return {error:"学习通作业列表的页码无法识别"};
    if(previousPage && index<=previousPage)return {};
    const rows=[...document.querySelectorAll(".bottomList li[data]")];
    // The official empty template renders a decorative marker without any “暂无作业” text.
    const emptyMarker = document.querySelector(".content .main.task-list .has-content > .null-data");
    const hasVisibleEmpty = document.readyState === "complete" && emptyMarker &&
      !emptyMarker.hidden && emptyMarker.getClientRects().length > 0;
    if (!rows.length && !hasVisibleEmpty && !document.body.innerText.includes("暂无作业")) return {waiting:"list"};
    if (rows.length > 1000) return {error:"学习通作业列表格式发生变化"};
    const assignmentFields=[];
    for(const row of rows){
      const rawStatus=row.querySelector(".status")?.textContent.trim(), title=row.querySelector(".right-content .overHidden2")?.textContent.trim();
      if(!rawStatus||!title)return {error:"学习通作业列表格式发生变化"};
      let workId = null;
      try { workId = new URL(row.getAttribute("data"),location.href).searchParams.get("workId") || ""; } catch {}
      const time = row.querySelector(".time");
      const due = time?.textContent.trim() || "";
      const deadline = time?.getAttribute("title")?.trim() || "";
      assignmentFields.push({title,rawStatus,workId,due,deadline});
    }
    const more=document.querySelector("#page .xl-nextPage:not(.xl-disabled)");
    const section=document.querySelector(".top-back h2")?.textContent.trim() || "";
    return {assignmentFields,index,more:!!more,section};
  }
  return {};
})
