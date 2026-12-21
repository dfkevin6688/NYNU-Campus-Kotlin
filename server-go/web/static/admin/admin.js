// 管理后台敏感操作二次确认（外置脚本，CSP script-src 'self'）。
// 表单通过 data-confirm 声明确认文案；设备封禁使用更明确的专用文案。
(function () {
  document.addEventListener('submit', function (ev) {
    var form = ev.target;
    if (!form || !form.getAttribute) return;
    var message = form.getAttribute('data-confirm');
    if (!message && ev.submitter && ev.submitter.getAttribute) {
      message = ev.submitter.getAttribute('data-confirm');
    }
    if (!message) return;
    var select = form.querySelector('select[name="action"]');
    if (select && select.value === 'ban') {
      message = '确认封禁该设备？封禁后该设备的所有请求会被拒绝，可在本页“解封设备”恢复。';
    }
    if (!window.confirm(message)) {
      ev.preventDefault();
      ev.stopPropagation();
    }
  }, true);
})();

// 业务监控面板：仅管理员可见的 /admin/monitor.json（同源 Basic 认证），
// 原生 DOM + SVG 渲染；手动刷新 + 15s 自动刷新，页面不可见时暂停，无外部依赖。
(function () {
  var REFRESH_MS = 15000;

  function esc(v) {
    return String(v == null ? '' : v).replace(/[&<>"']/g, function (ch) {
      return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch];
    });
  }
  function has(v) { return v !== null && v !== undefined && v !== '' && isFinite(Number(v)); }
  function num(v, d) { return has(v) ? Number(v).toFixed(d === undefined ? 1 : d) : '暂无数据'; }
  function int(v) { return has(v) ? Math.round(Number(v)).toLocaleString('zh-CN') : '暂无数据'; }
  function pct(v) { return has(v) ? Number(v).toFixed(2) + '%' : '暂无数据'; }
  function bytes(v) {
    if (!has(v)) return '暂无数据';
    var n = Number(v), u = ['B', 'KiB', 'MiB', 'GiB', 'TiB'], i = 0;
    while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
    return (i === 0 ? n.toFixed(0) : n.toFixed(1)) + ' ' + u[i];
  }
  function uptime(s) {
    if (!has(s)) return '暂无数据';
    s = Math.floor(Number(s));
    var d = Math.floor(s / 86400), h = Math.floor((s % 86400) / 3600), m = Math.floor((s % 3600) / 60);
    return (d ? d + '天 ' : '') + h + '小时 ' + m + '分';
  }
  function shortTime(iso) {
    if (!iso) return '暂无数据';
    return String(iso).replace('T', ' ').replace(/(\+[0-9:]+|Z)$/, '').slice(0, 19);
  }
  function hhmm(minute) {
    var d = new Date(Number(minute) * 60000);
    if (isNaN(d.getTime())) return '';
    return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
  }
  function card(label, value, sub) {
    return '<div class="mon-kpi"><span>' + esc(label) + '</span><strong>' + esc(value) + '</strong><small>' + esc(sub || '') + '</small></div>';
  }
  function table(headers, rows, empty) {
    if (!rows || !rows.length) return '<p class="mon-empty">' + esc(empty || '暂无数据') + '</p>';
    var h = '<div class="table-scroll"><table><thead><tr>';
    headers.forEach(function (x) { h += '<th>' + esc(x) + '</th>'; });
    h += '</tr></thead><tbody>';
    rows.forEach(function (r) {
      h += '<tr>';
      r.forEach(function (c) { h += '<td>' + esc(c == null ? '暂无数据' : c) + '</td>'; });
      h += '</tr>';
    });
    return h + '</tbody></table></div>';
  }
  function kv(pairs) {
    var h = '<dl class="mon-kv">';
    pairs.forEach(function (p) { h += '<dt>' + esc(p[0]) + '</dt><dd>' + p[1] + '</dd>'; });
    return h + '</dl>';
  }
  function poolText(p) {
    if (!p) return '暂无数据';
    return 'open ' + int(p.open) + '/' + int(p.max_open) + ' · 使用中 ' + int(p.in_use) + ' · 空闲 ' + int(p.idle) +
      ' · 等待 ' + int(p.wait_count) + ' 次/' + num(p.wait_duration_ms, 1) + ' ms';
  }
  function chartSVG(trend) {
    var pts = (trend && trend.minutes) || [];
    var maxReq = 0, maxErr = 0;
    pts.forEach(function (p) {
      if (p.requests > maxReq) maxReq = p.requests;
      var e = (p.s4xx || 0) + (p.s5xx || 0);
      if (e > maxErr) maxErr = e;
    });
    if (!pts.length || maxReq === 0) return '<p class="mon-empty">暂无请求数据（统计起始于服务启动）</p>';
    var W = 640, H = 150, left = 38, right = 632, top = 12, bottom = 118;
    var plotW = right - left, plotH = bottom - top;
    var step = plotW / pts.length;
    var barW = Math.max(1, step - 1.5);
    var svg = '<svg class="mon-chart" viewBox="0 0 ' + W + ' ' + H + '" role="img" aria-label="最近60分钟请求量与错误趋势">';
    var g;
    for (g = 0; g <= 3; g++) {
      var y = top + plotH * g / 3;
      svg += '<line class="mon-grid" x1="' + left + '" y1="' + y.toFixed(1) + '" x2="' + right + '" y2="' + y.toFixed(1) + '"/>';
      svg += '<text x="2" y="' + (y + 3).toFixed(1) + '">' + int(Math.round(maxReq * (3 - g) / 3)) + '</text>';
    }
    var errPts = [];
    pts.forEach(function (p, i) {
      var x = left + i * step;
      var h = maxReq ? (p.requests / maxReq) * plotH : 0;
      var ybar = bottom - h;
      svg += '<rect class="mon-bar" x="' + (x + 0.5).toFixed(1) + '" y="' + ybar.toFixed(1) + '" width="' + barW.toFixed(1) +
        '" height="' + Math.max(0, h).toFixed(1) + '"><title>' + esc(hhmm(p.bucket)) + ' 请求 ' + int(p.requests) +
        ' · 2xx ' + int(p.s2xx) + ' · 4xx ' + int(p.s4xx) + ' · 5xx ' + int(p.s5xx) + '</title></rect>';
      var e = (p.s4xx || 0) + (p.s5xx || 0);
      var ey = maxErr ? bottom - (e / maxErr) * plotH : bottom;
      errPts.push((x + step / 2).toFixed(1) + ',' + ey.toFixed(1));
      if (e > 0) svg += '<circle class="mon-err-dot" cx="' + (x + step / 2).toFixed(1) + '" cy="' + ey.toFixed(1) + '" r="1.8"><title>' + esc(hhmm(p.bucket)) + ' 错误 ' + int(e) + '</title></circle>';
    });
    svg += '<polyline class="mon-err-line" points="' + errPts.join(' ') + '"/>';
    svg += '<text x="' + left + '" y="146">' + esc(hhmm(pts[0].bucket)) + '</text>';
    svg += '<text x="' + (right - 36) + '" y="146">' + esc(hhmm(pts[pts.length - 1].bucket)) + '</text>';
    svg += '</svg>';
    svg += '<p class="mon-note">蓝柱：每分钟请求量（左轴） · 红线/红点：每分钟 4xx+5xx 错误数（独立最大值 ' + int(maxErr) + '） · 左轴最大值 ' + int(maxReq) + '</p>';
    return svg;
  }

  function renderPanel(root, data) {
    var body = root.querySelector('[data-monitor-body]');
    var updated = root.querySelector('[data-monitor-updated]');
    if (!body) return;
    if (!data || !data.monitor) {
      body.innerHTML = '<p class="mon-empty">监控数据暂不可用（暂无数据）</p>';
      return;
    }
    if (updated) updated.textContent = '更新于 ' + shortTime(data.generated_at);
    var m = data.monitor;
    if (!m.enabled) {
      body.innerHTML = '<p class="mon-empty">业务监控已关闭（NYNU_MONITOR_ENABLED=0）；未采集请求与图片指标。</p>';
      return;
    }
    var c = m.classes || {}, lat = m.latency || {}, img = m.image || {}, rt = m.runtime || {}, hd = m.hd || {};
    var db = data.database || {}, pools = db.pools || {}, media = data.media || {}, enc = media.encoder || {}, backup = data.backup || {};
    var total = m.total_requests || 0;
    var errCount = (c.s4xx || 0) + (c.s5xx || 0);
    var errRate = total > 0 ? (errCount * 100 / total) : null;
    var html = '<div class="mon-kpis">' +
      card('当前请求速率', num(m.current_rps, 2) + ' req/s', '近 ' + int(m.rps_window_seconds) + ' 秒滑动平均') +
      card('请求量 5m / 1h / 24h', int(m.requests_5m) + ' / ' + int(m.requests_1h) + ' / ' + int(m.requests_24h), '累计 ' + int(total) + ' 次 · 统计起始 ' + shortTime(m.started_at)) +
      card('响应耗时', '平均 ' + num(lat.avg_ms, 1) + ' ms', 'P50 ' + num(lat.p50_ms, 1) + ' · P95 ' + num(lat.p95_ms, 1) + ' · P99 ' + num(lat.p99_ms, 1) + ' ms') +
      card('状态码与错误率', '2xx ' + int(c.s2xx) + ' · 4xx ' + int(c.s4xx) + ' · 5xx ' + int(c.s5xx), '3xx ' + int(c.s3xx) + ' · 错误率(4xx+5xx) ' + pct(errRate)) +
      '</div><div class="mon-kpis">' +
      card('服务运行', uptime(rt.uptime_seconds), '版本 ' + esc(rt.version || '暂无数据') + ' · 构建 ' + shortTime(rt.build_time)) +
      card('图片上传', int(img.uploads) + ' 次', '成功 ' + int(img.success) + ' · 失败 ' + int(img.fail) + ' · 平均 ' + num(img.avg_ms, 1) + ' ms · P95 ' + num(img.p95_ms, 1) + ' ms') +
      card('图片处理队列', '处理中 ' + int(img.active_jobs) + ' · 等待 ' + int(img.waiting_jobs), '媒体 worker 池实时值') +
      card('WebP 编码器', esc(enc.mode || '暂无数据'), (enc.fallback ? '回退：转译 Go 编码器' : '原生动态库') + ' · ' + esc(enc.build_tag || '')) +
      '</div>';

    html += '<div class="mon-section"><h3>请求量与错误趋势（最近 60 分钟）</h3>' + chartSVG(m.trend) + '</div>';

    var routes = (m.routes || []).slice();
    var byReq = routes.slice().sort(function (a, b) { return b.requests - a.requests; }).slice(0, 8);
    var bySlow = routes.filter(function (r) { return has(r.avg_ms); }).sort(function (a, b) { return b.avg_ms - a.avg_ms; }).slice(0, 8);
    var byErr = routes.filter(function (r) { return r.requests > 0 && has(r.error_rate_pct); }).sort(function (a, b) { return b.error_rate_pct - a.error_rate_pct; }).slice(0, 8);
    function routeRows(list, full) {
      return list.map(function (r) {
        if (!full) return [r.route, int(r.requests), num(r.avg_ms, 1) + ' ms', num(r.p95_ms, 1) + ' ms', pct(r.error_rate_pct), int(r.s5xx)];
        return [r.route, int(r.requests), int(r.s4xx), int(r.s5xx), pct(r.error_rate_pct), num(r.avg_ms, 1) + ' ms'];
      });
    }
    html += '<div class="mon-section"><h3>API 性能排行（规范化路由）</h3><div class="mon-tables">' +
      '<div class="mon-table-card"><h4>请求量最高</h4>' + table(['接口', '请求', '平均', 'P95', '错误率', '5xx'], routeRows(byReq, false), '暂无接口数据') + '</div>' +
      '<div class="mon-table-card"><h4>响应最慢（平均耗时）</h4>' + table(['接口', '请求', '平均', 'P95', '错误率', '5xx'], routeRows(bySlow, false), '暂无接口数据') + '</div>' +
      '<div class="mon-table-card"><h4>错误率最高（4xx+5xx）</h4>' + table(['接口', '请求', '4xx', '5xx', '错误率', '平均'], routeRows(byErr, true), '暂无接口数据') + '</div>' +
      '</div><p class="mon-note">P50/P95/P99 基于最近 ' + int(m.latency_sample_window) + ' 个请求样本（每路由最近 256 个样本）；平均值为累计值。未记录原始请求、路径 ID、令牌或请求体。</p></div>';

    html += '<div class="mon-section"><h3>数据库与备份</h3><div class="mon-tables">' +
      '<div class="mon-table-card"><h4>SQLite 文件与连接池</h4>' + kv([
        ['数据库文件', esc(db.path || '暂无数据')],
        ['数据库大小', bytes(db.file_bytes) + ' · WAL ' + bytes(db.wal_bytes)],
        ['读连接池', esc(poolText(pools.read))],
        ['写连接池', esc(poolText(pools.write))],
        ['SQLITE_BUSY', int(db.sqlite_busy) + ' 次'],
        ['SQLITE_LOCKED', int(db.sqlite_locked) + ' 次']
      ]) + '<p class="mon-note">文件大小为 os.Stat 即时值；连接池/等待来自 database/sql；刷新不执行全库完整性检查。</p></div>' +
      '<div class="mon-table-card"><h4>最近备份与校验</h4>' +
      (backup.available ? kv([
        ['最近成功备份时间', shortTime(backup.backup_at)],
        ['最近备份尝试', shortTime(backup.last_operation_at)],
        ['最近备份结果', backup.backup_ok === true ? '成功' : (backup.backup_ok === false ? '失败' : '暂无数据')],
        ['完整性校验', esc(backup.integrity || backup.integrity_check || '暂无数据')],
        ['最近校验时间', shortTime(backup.verify_at)],
        ['校验结果', backup.verify_ok === true ? '通过' : (backup.verify_ok === false ? '失败' : '暂无数据')],
        ['最近操作', esc(backup.last_operation || '暂无数据')],
        ['备份目录', esc(backup.backup_dir || '暂无数据')],
        ['异地备份', backup.offsite_configured === true
          ? (backup.offsite_ok === true ? '已配置 · 最近上传成功' : (backup.offsite_ok === false ? '已配置 · 最近上传失败' : '已配置'))
          : '未配置（当前仅本机备份）'],
        ['异地目标', esc(backup.offsite_target || '暂无数据')],
        ['最近异地备份', shortTime(backup.offsite_at)],
        ['异地备份说明', esc(backup.offsite_error || backup.offsite_message || '暂无数据')]
      ]) : '<p class="mon-empty">' + esc(backup.message || '暂无备份记录') + '</p>') +
      '<p class="mon-note">来源：nynu-campus-backup 写入的 backup-status.json；缺失或无法解析时显示暂无数据。未配置异地存储时提示“当前仅本机备份”。</p></div>' +
      '</div></div>';

    var dirs = (media.dirs || []).map(function (d) { return [d.name, int(d.files), bytes(d.bytes)]; });
    var groups = media.groups || {};
    html += '<div class="mon-section"><h3>图片处理与存储</h3><div class="mon-tables">' +
      '<div class="mon-table-card"><h4>上传与媒体处理</h4>' + kv([
        ['上传次数 / 成功 / 失败', int(img.uploads) + ' / ' + int(img.success) + ' / ' + int(img.fail)],
        ['处理耗时', '平均 ' + num(img.avg_ms, 1) + ' ms · P50 ' + num(img.p50_ms, 1) + ' · P95 ' + num(img.p95_ms, 1) + ' ms'],
        ['媒体任务队列', '处理中 ' + int(img.active_jobs) + ' · 等待 ' + int(img.waiting_jobs)],
        ['WebP 编码器', esc((enc.mode || '暂无数据') + ' · ' + (enc.build_tag || '') + (enc.fallback ? ' · 回退' : ''))],
        ['动态库错误', esc(enc.dynamic_error || '无')],
        ['已加载动态库', esc((enc.loaded_libs || []).join(', ') || '无')],
        ['原图归档 / 缩略图', int((groups.originals || {}).files) + ' 个 / ' + bytes((groups.originals || {}).bytes) + ' · ' + int((groups.thumbs || {}).files) + ' 个 / ' + bytes((groups.thumbs || {}).bytes)],
        ['公开派生 / 待审派生', int((groups.public_derived || {}).files) + ' 个 / ' + bytes((groups.public_derived || {}).bytes) + ' · ' + int((groups.pending || {}).files) + ' 个 / ' + bytes((groups.pending || {}).bytes)],
        ['封面源文件', int((groups.cover_sources || {}).files) + ' 个 / ' + bytes((groups.cover_sources || {}).bytes)]
      ]) + '</div>' +
      '<div class="mon-table-card"><h4>媒体目录明细</h4>' + table(['目录', '文件数', '占用'], dirs, '暂无文件') + '</div>' +
      '</div></div>';

    html += '<div class="mon-section"><h3>高清地图下载（设备凭据版）</h3><div class="mon-tables">' +
      '<div class="mon-table-card"><h4>二维码/清单与授权结果</h4>' + kv([
        ['清单请求', int(hd.manifest_requests) + ' 次（授权通过 ' + int(hd.manifest_authorized) + '）'],
        ['清单未授权/受限', '401 ' + int(hd.manifest_unauthorized) + ' · 403 ' + int(hd.manifest_forbidden) + ' · 426 ' + int(hd.manifest_upgrade_required) + ' · 429 ' + int(hd.manifest_rate_limited)],
        ['清单未发布/关闭', '404 ' + int(hd.manifest_not_found) + ' · 503 ' + int(hd.manifest_disabled) + ' · 其他 ' + int(hd.manifest_other)]
      ].map(function (p) { return [p[0], esc(p[1])]; })) + '</div>' +
      '<div class="mon-table-card"><h4>文件请求与流量</h4>' + kv([
        ['文件请求（授权判定次数）', int(hd.file_requests) + ' 次（非实际完成下载数）'],
        ['200 全量 / 206 续传 / 304 未变更', int(hd.file_authorized_200) + ' / ' + int(hd.file_partial_206) + ' / ' + int(hd.file_not_modified_304)],
        ['401 / 403 / 404 / 416', int(hd.file_unauthorized_401) + ' / ' + int(hd.file_forbidden_403) + ' / ' + int(hd.file_not_found_404) + ' / ' + int(hd.file_range_not_satisfiable_416)],
        ['426 / 429 / 503 / 其他', int(hd.file_upgrade_required_426) + ' / ' + int(hd.file_rate_limited_429) + ' / ' + int(hd.file_disabled_503) + ' / ' + int(hd.file_other)],
        ['X-Accel 交由 Nginx 发送', int(hd.xaccel_delegated_requests) + ' 次'],
        ['Go 直接写出字节', bytes(hd.go_direct_bytes)],
        ['Nginx 实际发送流量', '暂无数据（以 Nginx access log 为准）']
      ].map(function (p) { return [p[0], esc(p[1])]; })) + '<p class="mon-note">' + esc(hd.nginx_traffic_note || '') + '</p></div>' +
      '</div></div>';

    html += '<div class="mon-section"><h3>Go 运行状态</h3><div class="mon-tables">' +
      '<div class="mon-table-card"><h4>进程与内存</h4>' + kv([
        ['服务版本 / 构建时间', esc((rt.version || '暂无数据') + ' · ' + shortTime(rt.build_time))],
        ['启动时间 / 运行时长', shortTime(rt.started_at) + ' · ' + uptime(rt.uptime_seconds)],
        ['Go 版本', esc(rt.go_version || '暂无数据')],
        ['Goroutine 数', int(rt.goroutines) + '（runtime/metrics ' + int(rt.runtime_metrics_goroutines) + '）'],
        ['GOMAXPROCS / CPU', int(rt.gomaxprocs) + ' / ' + int(rt.num_cpu)],
        ['GC 次数 / 暂停累计', int(rt.gc_count) + ' 次 / ' + num(rt.gc_pause_total_ms, 1) + ' ms']
      ]) + '</div>' +
      '<div class="mon-table-card"><h4>堆与异常</h4>' + kv([
        ['HeapAlloc / HeapInuse', num(rt.heap_alloc_mb, 2) + ' / ' + num(rt.heap_inuse_mb, 2) + ' MiB'],
        ['HeapSys / HeapObjects', num(rt.heap_sys_mb, 2) + ' / ' + num(rt.heap_objects_mb, 2) + ' MiB'],
        ['进程实际 RSS', rt.process_rss_mb === null || rt.process_rss_mb === undefined ? '暂无数据' : num(rt.process_rss_mb, 1) + ' MiB'],
        ['recover panic 次数', int(rt.panics)],
        ['最近异常记录', (m.recent_errors || []).length ? '见下表' : '暂无异常（统计起始于服务启动）'],
        ['服务健康状态', '<span class="ok">监控接口响应正常</span>']
      ]) + '</div>' +
      '</div><div class="mon-section"><h3>最近异常（最多 24 条，无请求内容）</h3>' +
      table(['时间', '规范化接口', '状态', '类型'], (m.recent_errors || []).map(function (e) {
        return [shortTime(e.time), e.route, e.status, e.kind];
      }), '暂无异常记录（统计起始于服务启动）') + '</div></div>';

    body.innerHTML = html;
  }

  function initPanel(root) {
    var url = root.getAttribute('data-monitor-url');
    if (!url) return;
    var busy = false;
    function refresh() {
      if (busy || document.hidden) return;
      busy = true;
      fetch(url, {credentials: 'same-origin', cache: 'no-store', headers: {'Accept': 'application/json'}})
        .then(function (resp) {
          if (!resp.ok) throw new Error('HTTP ' + resp.status);
          return resp.json();
        })
        .then(function (data) { renderPanel(root, data); })
        .catch(function (err) {
          var body = root.querySelector('[data-monitor-body]');
          if (body) body.innerHTML = '<p class="mon-empty">监控数据暂不可用（' + esc(err && err.message ? err.message : '请求失败') + '）；已保留页面其他内容。</p>';
        })
        .then(function () { busy = false; });
    }
    var btn = root.querySelector('[data-monitor-refresh]');
    if (btn) btn.addEventListener('click', function (e) { e.preventDefault(); refresh(); });
    refresh();
    var timer = setInterval(refresh, REFRESH_MS);
    document.addEventListener('visibilitychange', function () {
      if (document.hidden) {
        clearInterval(timer);
        timer = null;
      } else if (!timer) {
        refresh();
        timer = setInterval(refresh, REFRESH_MS);
      }
    });
  }

  function boot() {
    var roots = document.querySelectorAll('[data-monitor-root]');
    for (var i = 0; i < roots.length; i++) initPanel(roots[i]);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
