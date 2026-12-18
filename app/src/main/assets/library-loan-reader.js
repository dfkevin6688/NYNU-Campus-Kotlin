
(async () => {
  window.__nynuLibStage = "start";
  if (location.origin !== "https://mfindnynu.libsp.cn") return {error:"origin"};
  window.__nynuLibStage = "origin-ok";
  // App 的 WebView 里 fetch 会挂住不返回（见交接文档「已知的坑」），这里统一用 XHR。
  const send = (method, path, body, headers) => new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open(method, path, true);
    xhr.timeout = 18000;
    for (const [key, value] of Object.entries(headers)) xhr.setRequestHeader(key, value);
    xhr.onload = () => resolve(xhr);
    xhr.onerror = xhr.ontimeout = () => reject(Error("response"));
    xhr.send(body == null ? null : body);
  });
  try {
    const call = async (path, args, group) => {
      const headers = {Accept:"application/json"};
      if (group) headers.groupcode = group;
      if (args !== undefined) headers["Content-Type"]="application/json";
      const xhr = await send(args === undefined ? "GET" : "POST", path,
        args === undefined ? null : JSON.stringify(args), headers);
      if (xhr.status === 401 || xhr.status === 403) throw Error("login");
      if (xhr.status < 200 || xhr.status >= 300 ||
          !/json/i.test(xhr.getResponseHeader("content-type") || "")) throw Error("response");
      return JSON.parse(xhr.responseText);
    };
    const config = await call("/find/homePage/getGroupCode", {mappingPath:""});
    const group = String(config?.data?.groupCode || "");
    if (!/^[0-9]{1,12}$/.test(group)) throw Error("response");
    const params = {page:1,rows:20,searchType:1,searchContent:"",sortType:0,startDate:null,endDate:null};
    const [current, history] = await Promise.all([
      call("/find/loanInfo/loanList", params, group),
      call("/find/loanInfo/loanHistoryList", params, group)
    ]);
    if (current?.success !== true || history?.success !== true) throw Error("login");
    // Cross the bridge with only the lending fields Kotlin will consume.
    // Do not expose arbitrary provider fields, profile data, or unbounded result bodies.
    const shortlist = (data, fields) => {
      if (!Array.isArray(data?.searchResult)) throw Error("response");
      const rows = data.searchResult.slice(0,20).map(row => {
        if (!row || typeof row !== "object") throw Error("response");
        const item = {};
        for (const key of fields) {
          const value = row[key];
          if (typeof value === "string" && value.length > 4096) throw Error("response");
          if (value != null) item[key] = typeof value === "object" ? true : value;
        }
        return item;
      });
      const total = data.numFound;
      if (typeof total === "string" && total.length > 80) throw Error("response");
      return {rows, size:data.searchResult.length, total: typeof total === "object" ? null : total};
    };
    const labels = ["title","bookTitle","titleName","bookName","name"];
    return {current:shortlist(current.data,[...labels,"loanId","normReturnDate"]),
      history:shortlist(history.data,[...labels,"returnDate"])};
  } catch(e) {
    return {error:e?.message==="login" ? "login" : "response"};
  }
})()
