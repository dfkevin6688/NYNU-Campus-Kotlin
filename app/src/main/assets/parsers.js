// 教务 / 门户页面的纯解析（严格来说：只接收 DOM 或文本，不读 location、不发请求）。
//
// 用法：
//   1. Java 注入时把本文件拼在读者脚本外面，读者通过闭包拿到 NYNUParsers；
//   2. Node 单测直接 require，用 jsdom 造 Document 做断言。
//
// 这里出现的错误都带 code：invalid_data（页面格式变了）、login_required 由读者自己抛。
// 读者脚本只负责「找到页面、等它加载完」，格式判断全部留在本文件，改版时只改一处。
var NYNUParsers = (function () {
  "use strict";

  function fail(code, message) {
    return Object.assign(new Error(message), {code});
  }

  /** 去掉空白并统一全角/兼容字符：教务页面的空格位置每次都不同。 */
  function clean(value) {
    return String(value == null ? "" : value).normalize("NFKC").replace(/\s+/g, "");
  }

  /** 只取节点文字并去掉首尾空格；null 节点返回空串。 */
  function text(node) {
    return node && typeof node.textContent === "string" ? node.textContent.trim() : "";
  }

  /** 页面可见文字。innerText 能拿到渲染后的换行，textContent 兜底。 */
  function bodyText(doc) {
    try {
      return (doc.body && (doc.body.innerText || doc.body.textContent)) || "";
    } catch (error) {
      return "";
    }
  }

  var TERM_PATTERN = /(\d{4})\s*[-–—]\s*(\d{4})\s*学年\s*第\s*([一二12])\s*学期/;

  /** 「2026-2027学年第一学期」→ 「2026-1」；学年不连续时返回空串。 */
  function termKey(value) {
    var match = String(value == null ? "" : value).match(TERM_PATTERN);
    if (!match || Number(match[2]) !== Number(match[1]) + 1) return "";
    return match[1] + "-" + ("一1".indexOf(match[3]) >= 0 ? "1" : "2");
  }

  /** 「[B1234] 高等数学」→ {code:"b1234", name:"高等数学"}；缺代码直接报错。 */
  function courseLabel(value) {
    var match = String(value == null ? "" : value).match(/^\s*[\[［]([a-z\d]+)[\]］]\s*(.+)$/i);
    if (!match) throw fail("invalid_data", "教务课程缺少代码或名称");
    return {code: match[1].toLowerCase(), name: match[2].trim()};
  }

  var DAY_NAMES = "一二三四五六日";

  /**
   * 「1-8周(单)星期一[1-2节]」→ {day, start, length, rule, weeks}
   * slotCount 是这所学校一天允许的最多节次，用来兜住脏数据。
   */
  function lessonTime(value, slotCount) {
    var normalized = clean(value);
    var match = normalized.match(
      /^\[([^\]]+)周\](?:\(([单双奇偶])\))?(?:星期|周)?([一二三四五六日天])\[(\d+)(?:[-–~至](\d+))?节\]$/,
    );
    if (!match) throw fail("invalid_data", "暂时无法识别教务平台返回的上课时间");
    var weeks = new Set();
    var parts = match[1].split(/[,、]/);
    for (var i = 0; i < parts.length; i++) {
      var range = parts[i].match(/^(\d+)(?:[-~–至](\d+))?$/);
      if (!range) throw fail("invalid_data", "教务平台的周次格式无法识别");
      var lo = +range[1];
      var hi = +(range[2] || range[1]);
      if (lo < 1 || hi > 24 || hi < lo) throw fail("invalid_data", "教学周超出支持范围");
      for (var week = lo; week <= hi; week++) {
        if (!match[2] || week % 2 === ("单奇".indexOf(match[2]) >= 0 ? 1 : 0)) weeks.add(week);
      }
    }
    var start = +match[4];
    var end = +(match[5] || match[4]);
    var slots = slotCount == null ? 12 : slotCount;
    if (!weeks.size || start < 1 || end > slots || end < start) {
      throw fail("invalid_data", "课程的周次或节次不完整");
    }
    return {
      day: match[3] === "天" ? 7 : DAY_NAMES.indexOf(match[3]) + 1,
      start: start,
      length: end - start + 1,
      rule: match[1] + "周" + (match[2] ? "(" + match[2] + ")" : ""),
      weeks: Array.from(weeks).sort(function (a, b) { return a - b; }),
    };
  }

  /** 表头 → 列下标；缺任意一列返回 null（说明表头改版了）。 */
  function columns(row, labels) {
    if (!row) return null;
    var headers = Array.prototype.map.call(row.cells || [], function (cell) { return clean(text(cell)); });
    var indices = {};
    var keys = Object.keys(labels);
    for (var i = 0; i < keys.length; i++) {
      var index = headers.indexOf(labels[keys[i]]);
      if (index < 0) return null;
      indices[keys[i]] = index;
    }
    return indices;
  }

  var REPORT_LABELS = {
    course: "课程/环节",
    credits: "学分",
    category: "类别",
    enrollment: "修读性质",
    method: "考核方式",
    grade: "成绩",
    earned: "获得学分",
    points: "绩点",
    creditPoints: "学分绩点",
    notes: "备注",
  };

  /**
   * 成绩报表（xscj.stuckcj_data.jsp）→ [{term, code, name, credits, grade, points, ...}]
   * 会核对学号、页数和每页记录数；任一不符都报错，宁可失败也不交出残缺成绩单。
   */
  function gradeReport(doc, account) {
    var body = bodyText(doc);
    // 学校在空查询时返回这句话，此时没有表也没有学号。
    if (body.indexOf("没有检索到记录") >= 0) return [];
    var owner = body.match(/学号[：:]\s*([\da-z-]+)/i);
    if (!owner || !account || owner[1].toLowerCase() !== String(account).toLowerCase()) {
      throw fail("invalid_data", "成绩单学号与当前教务账号不一致");
    }
    var pages = doc.querySelectorAll("body > .framework");
    var pagination = [];
    var pattern = /第\s*(\d+)\s*页\s*共\s*(\d+)\s*页/g;
    var match;
    while ((match = pattern.exec(body)) !== null) pagination.push(match);
    if (!pagination.length || pagination.length !== Number(pagination[0][2]) ||
        pagination.some(function (page, index) {
          return +page[1] !== index + 1 || +page[2] !== pagination.length;
        })) {
      throw fail("invalid_data", "教务成绩单未返回全部页面");
    }
    if (pages.length !== pagination.length) {
      throw fail("invalid_data", "教务成绩单页面数量不一致");
    }
    var items = [];
    var term = "";
    for (var p = 0; p < pages.length; p++) {
      var page = pages[p];
      var before = items.length;
      var summary = false;
      var tables = page.querySelectorAll("table");
      for (var t = 0; t < tables.length; t++) {
        var table = tables[t];
        var first = table.rows[0];
        if (!first) continue;
        var heading = first.cells.length === 1 ? text(first.cells[0]).match(/^学年学期[：:]\s*(.+)$/) : null;
        if (heading) term = termKey(heading[1]);
        var headers = Array.prototype.map.call(first.cells, function (cell) { return clean(text(cell)); });
        if (headers.indexOf("修读课程环节数") >= 0) summary = true;
        if (headers.indexOf(REPORT_LABELS.course) < 0 && headers.indexOf(REPORT_LABELS.grade) < 0) continue;
        var keys = columns(first, REPORT_LABELS);
        if (!keys) throw fail("invalid_data", "教务成绩单表头有变化");
        if (!term) throw fail("invalid_data", "成绩单课程缺少学期");
        for (var r = 1; r < table.rows.length; r++) {
          var row = table.rows[r];
          if (columns(row, REPORT_LABELS)) continue;
          var values = {};
          var rowKeys = Object.keys(keys);
          for (var k = 0; k < rowKeys.length; k++) {
            var cell = row.cells[keys[rowKeys[k]]];
            values[rowKeys[k]] = text(cell);
          }
          if (!values.course || row.cells.length !== first.cells.length) {
            throw fail("invalid_data", "成绩单含有不完整的课程记录");
          }
          var parsed = courseLabel(values.course);
          var item = {term: term, code: parsed.code, name: parsed.name};
          for (var key in values) if (key !== "course") item[key] = values[key];
          items.push(item);
        }
      }
      if (!summary && items.length === before) throw fail("invalid_data", "成绩单有页面缺少课程记录");
    }
    if (!items.length) throw fail("invalid_data", "成绩单未返回可读取的课程");
    return items;
  }

  var CURRICULUM_LABELS = {term: "学年学期", credits: "学分", method: "考核方式"};

  /**
   * 培养方案表格（table#keywords）→ 课程行。
   * 学期只在首行给出，向下继承；r 开头行号 + 至少 4 列才算数据行。
   */
  function curriculumRows(table, practice) {
    if (!table || !table.rows.length) throw fail("invalid_data", "培养方案表头有变化");
    var labels = {term: CURRICULUM_LABELS.term, course: practice ? "环节" : "课程",
      credits: CURRICULUM_LABELS.credits, method: CURRICULUM_LABELS.method};
    var keys = columns(table.rows[0], labels);
    if (!keys) throw fail("invalid_data", "培养方案表头有变化");
    var header = Array.prototype.map.call(table.rows[0].cells, function (cell) { return clean(text(cell)); });
    var categoryColumn = header.indexOf(practice ? "环节类别" : "课程类别");
    var hoursColumn = header.indexOf("总学时");
    var term = "";
    var rows = [];
    for (var i = 1; i < table.rows.length; i++) {
      var row = table.rows[i];
      if (!/^tr\d+$/.test(row.id || "") && row.cells.length < 4) continue;
      var value = function (key) { return text(row.cells[keys[key]]); };
      if (value("term")) term = termKey(value("term"));
      if (!term || !value("course")) throw fail("invalid_data", "培养方案课程或学期缺失");
      var parsed = courseLabel(value("course"));
      rows.push({
        term: term,
        code: parsed.code,
        name: parsed.name,
        credits: value("credits"),
        method: clean(value("method")),
        category: text(row.cells[categoryColumn]),
        hours: text(row.cells[hoursColumn]),
      });
    }
    return rows;
  }

  /**
   * SB11「按时间查空教室」结果 → {available:[{name, capacity}], more}
   * 表头是「教室 / 容量」；一行里按两列一组重复存放多个教室。
   */
  function visitAvailableClassroomCells(doc, accept) {
    var tables = Array.prototype.filter.call(doc.querySelectorAll("table"), function (table) {
      var cells = table.rows[0] && table.rows[0].cells;
      return text(cells && cells[0]) === "教室" && text(cells && cells[1]) === "容量";
    });
    var report = bodyText(doc);
    var explicitEmpty = /无符合条件|没有.*空闲教室|没有检索到记录|无记录/.test(report);
    if (!tables.length && !explicitEmpty && !/空闲教室一览表/.test(report)) {
      throw fail("invalid_data", "学校返回的空教室列表格式有变化");
    }
    for (var t = 0; t < tables.length; t++) {
      var rows = tables[t].rows;
      for (var r = 1; r < rows.length; r++) {
        var cells = rows[r].cells;
        for (var i = 0; i + 1 < cells.length; i += 2) {
          accept(text(cells[i]), text(cells[i + 1]));
        }
      }
    }
    return explicitEmpty;
  }

  function availableClassroomCells(doc) {
    var roomCells = [];
    var size = 0;
    var explicitEmpty = visitAvailableClassroomCells(doc, function (name, capacity) {
      if (!name && !capacity) return;
      size += JSON.stringify([name, capacity]).length + 1;
      if (name.length > 300 || capacity.length > 120 || roomCells.length >= 4000 || size > 120000) {
        throw fail("invalid_data", "空教室结果过大，请缩小筛选范围");
      }
      roomCells.push([name, capacity]);
    });
    return {roomCells: roomCells, explicitEmpty: explicitEmpty};
  }

  function availableClassrooms(doc) {
    var rooms = new Map();
    visitAvailableClassroomCells(doc, function (rawName, capacity) {
      var name = rawName.replace(/^(\S+)\s+(?=\1)/, "").replace(/\s+/g, " ");
      if (name && name.length <= 100) rooms.set(name, {name: name, capacity: capacity});
    });
    var seats = function (room) { return /^\d+$/.test(room.capacity) ? Number(room.capacity) : -1; };
    var ranked = Array.from(rooms.values()).sort(function (a, b) { return seats(b) - seats(a); });
    return {available: ranked.slice(0, 1000), more: rooms.size > 1000};
  }

  /** SB12「按教室看空闲」结果 → {schedule:[{period, unavailable[7]}]}；红色格表示已占用。 */
  function classroomPeriods(doc) {
    var tables = Array.prototype.filter.call(doc.querySelectorAll("table"), function (table) {
      return text(table.rows[0]).indexOf("空闲节次") >= 0;
    });
    if (!tables.length) {
      if (/无符合条件|无记录|未查到|没有检索到记录/.test(bodyText(doc))) return {schedule: []};
      throw fail("invalid_data", "学校返回的教室节次格式有变化");
    }
    var schedule = [];
    var rows = tables[0].rows;
    for (var r = 2; r < rows.length; r++) {
      var cells = Array.prototype.slice.call(rows[r].cells);
      if (cells.length !== 12 && cells.length !== 8) continue;
      schedule.push({
        period: text(cells[cells.length - 8]),
        unavailable: cells.slice(-7).map(function (cell) {
          return !!cell.style && cell.style.backgroundColor === "red";
        }),
      });
    }
    return {schedule: schedule};
  }

  /** 学籍页「姓名：张同学」这类字段 → 值。 */
  function fieldValue(doc, label) {
    var pattern = new RegExp(label + "\\s*[：:]\\s*([^\\s，,；;|]{1,40})");
    var match = bodyText(doc).match(pattern);
    return match ? match[1] : "";
  }

  return {
    clean: clean,
    text: text,
    bodyText: bodyText,
    termKey: termKey,
    courseLabel: courseLabel,
    lessonTime: lessonTime,
    columns: columns,
    gradeReport: gradeReport,
    curriculumRows: curriculumRows,
    availableClassrooms: availableClassrooms,
    availableClassroomCells: availableClassroomCells,
    classroomPeriods: classroomPeriods,
    fieldValue: fieldValue,
  };
})();

try { if (typeof module === "object" && module && module.exports) module.exports = NYNUParsers; } catch (ignored) { /* 页面自带的打包器可能把 module 占掉 */ }
