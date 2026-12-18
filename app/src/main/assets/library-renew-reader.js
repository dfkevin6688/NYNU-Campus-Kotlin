
(async (ids) => {
  if (location.origin !== "https://mfindnynu.libsp.cn") return {error:"origin"};
  const list = Array.isArray(ids) ? ids.filter(x => typeof x === "string" && x && x.length <= 128).slice(0, 20) : [];
  if (!list.length) return {error:"input"};
  // 与借阅读取同理：WebView 里 fetch 会挂住，改 XHR。
  const send = (path, body, headers) => new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", path, true);
    xhr.timeout = 20000;
    for (const [key, value] of Object.entries(headers)) xhr.setRequestHeader(key, value);
    xhr.onload = () => resolve(xhr);
    xhr.onerror = xhr.ontimeout = () => reject(Error("response"));
    xhr.send(JSON.stringify(body));
  });
  try {
    const call = async (path, body, group) => {
      const headers = {Accept:"application/json", "Content-Type":"application/json"};
      if (group) headers.groupcode = group;
      const xhr = await send(path, body, headers);
      if (xhr.status === 401 || xhr.status === 403) throw Error("login");
      if (xhr.status < 200 || xhr.status >= 300) throw Error("response");
      return JSON.parse(xhr.responseText);
    };
    const config = await call("/find/homePage/getGroupCode", {mappingPath:""}, "");
    const group = String(config?.data?.groupCode || "");
    if (!/^[0-9]{1,12}$/.test(group)) throw Error("response");
    const params = {page:1, rows:50, searchType:1, searchContent:"", sortType:0, startDate:null, endDate:null};
    // 续借前后各读一次，用"到期日有没有变"判断逐本结果——服务端只说整体成功。
    const dues = reply => {
      const rows = Array.isArray(reply?.data?.searchResult) ? reply.data.searchResult : [];
      const map = new Map();
      for (const row of rows)
        if (row && typeof row.loanId === "string") map.set(row.loanId, typeof row.normReturnDate === "string" ? row.normReturnDate : "");
      return map;
    };
    const before = dues(await call("/find/loanInfo/loanList", params, group));
    const reply = await call("/find/lendbook/reNew", list, group);
    if (reply?.success === false) return {error:"renew", message:String(reply?.message || "")};
    const after = dues(await call("/find/loanInfo/loanList", params, group));
    return {results: list.map(id => {
      const was = before.get(id), now = after.get(id);
      if (now === undefined) return {id, status:"unknown", dueDate:""};
      if (now && now !== was) return {id, status:"confirmed", dueDate:now};
      return {id, status:"failed", dueDate:was || ""};
    })};
  } catch (e) {
    return {error: e?.message === "login" ? "login" : "response"};
  }
})
