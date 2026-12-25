(() => {
  'use strict';

  const page = document.querySelector('[data-cats-admin]');
  if (!page) return;

  const find = (selector, within = page) => within.querySelector(selector);
  const all = (selector, within = page) => Array.from(within.querySelectorAll(selector));
  const root = new URL(page.dataset.adminRoot + '/', location.href);
  let notice = find('[data-photo-notice]', page) || document.querySelector('[data-photo-notice]');
  if (!notice) notice = document.createElement('p');
  notice.dataset.photoNotice = '';
  notice.setAttribute('role', 'status');
  notice.className = 'sub';
  if (!notice.isConnected) page.prepend(notice);
  const filter = page.dataset.catFilter;
  const areas = new Map([['east', '东区'], ['central', '中区'], ['west', '西区']]);
  const statusLabels = {pending: '待审核', approved: '已公开', rejected: '已驳回', cancelled: '已撤销'};

  function element(tag, value, className) {
    const node = document.createElement(tag);
    if (value != null) node.textContent = value;
    if (className) node.className = className;
    return node;
  }

  function labelled(text, control) {
    const label = element('label', text);
    label.append(control);
    return label;
  }

  function areaOptions(select) {
    for (const [value, label] of areas) select.add(new Option(label, value));
    return select;
  }

  function photoPath(id) {
    return 'photos/' + encodeURIComponent(id);
  }

  function apiError(status, body, retryAfter) {
    return Object.assign(new Error(body?.error || '请求失败（HTTP ' + status + '）'), {
      status, code: body?.code, retryAfter,
    });
  }

  async function request(path, options = {}) {
    const response = await fetch(new URL('api/' + path, root), {
      credentials: 'same-origin', cache: 'no-store', ...options,
    });
    const body = await response.json().catch(() => null);
    if (!response.ok || !body) throw apiError(response.status, body, response.headers.get('Retry-After'));
    return body;
  }

  async function session() {
    const actor = await request('session');
    if (actor.role !== 'super_admin' || !actor.username || !actor.csrf) {
      throw new Error('需要照片管理权限，请重新登录管理后台。');
    }
    return actor;
  }

  async function write(path, method, payload) {
    const actor = await session();
    return request(path, {
      method, headers: {'X-NYNU-CSRF': actor.csrf, 'Content-Type': 'application/json'},
      body: JSON.stringify(payload),
    });
  }

  function retryDelay(value, fallback) {
    if (value == null || value.trim() === '') return fallback;
    if (/^\d+$/.test(value)) return Number(value) * 1000;
    const date = Date.parse(value);
    return Number.isFinite(date) ? Math.max(0, date - Date.now()) : fallback;
  }

  function catInput(value) {
    const ids = value.split(/[,，]/).map(id => id.trim()).filter(Boolean);
    if (ids.length < 1 || ids.length > 8 || ids.length !== new Set(ids).size) {
      throw new Error('请填写 1–8 个不同的猫咪编号。');
    }
    return ids;
  }

  // Uploads use one immutable payload per attempted key. An uncertain item
  // keeps that payload and key, even when the user changes another item.
  function setupUpload() {
    const section = find('[data-cat-upload]');
    const form = find('[data-upload-form]', section);
    const inputs = form.elements;
    const list = find('[data-upload-items]', section);
    const status = find('[data-upload-status]', section);
    const progress = find('progress', section);
    const send = find('[data-upload-send]', section);
    const clear = find('[data-upload-clear]', section);
    const fields = find('[data-upload-fields]', section);
    const labels = {queued: '待上传', sending: '上传中', failed: '失败', unknown: '待核对', accepted: '已受理'};
    const maxBytes = 4 * 1024 * 1024;
    let items = [];
    let enabled = false;
    let running = false;
    let locked = false;
    let batchActor;
    let blockedUntil = 0;

    areaOptions(inputs.region);

    function show() {
      fields.disabled = locked || running || !enabled;
      send.disabled = !enabled || running || !items.some(item => item.state === 'queued');
      send.textContent = locked ? '继续上传待发送照片' : '上传本批';
      clear.disabled = running || !items.length;
      progress.parentElement.hidden = !items.length;
      progress.max = Math.max(items.length, 1);
      progress.value = items.filter(item => ['accepted', 'failed', 'unknown'].includes(item.state)).length;
      for (const item of items) {
        item.result.textContent = labels[item.state] + (item.message ? ' · ' + item.message : '');
        item.fields.disabled = running || item.state === 'accepted' || item.state === 'unknown';
        item.retry.hidden = !['failed', 'unknown'].includes(item.state);
        item.retry.disabled = running || !enabled || !item.valid;
        item.retry.textContent = item.state === 'unknown' ? '核对后安全重试' : '重试此张';
      }
    }

    function addItem(file) {
      const valid = file.size > 0 && file.size <= maxBytes && (!file.type || file.type.startsWith('image/'));
      const item = {
        file, valid, state: valid ? 'queued' : 'failed',
        message: valid ? '' : '请选择非空图片，单张最多 4 MiB。',
      };
      const row = element('li', null, 'cat-upload-item');
      row.append(element('strong', file.name));
      item.result = element('span', null, 'sub cat-upload-state');
      row.append(item.result);
      const details = element('details');
      details.append(element('summary', '单张设置'));
      item.fields = element('fieldset', null, 'form-grid');
      item.region = areaOptions(element('select'));
      item.region.add(new Option('沿用批次区域', 'inherit'), 0);
      item.region.add(new Option('清空区域', ''), 1);
      item.region.value = 'inherit';
      item.cats = element('input');
      item.cats.type = 'text';
      item.cats.placeholder = '留空时沿用批次猫咪';
      item.group = element('input');
      item.group.type = 'checkbox';
      const groupLabel = element('label', null, 'cat-check');
      groupLabel.append(item.group, '标为合照');
      item.caption = element('input');
      item.caption.type = 'text';
      item.caption.maxLength = 120;
      item.fields.append(labelled('拍摄区域', item.region), labelled('猫咪编号', item.cats),
        labelled('照片说明', item.caption), groupLabel);
      details.append(item.fields);
      item.retry = element('button', '重试此张', 'quiet');
      item.retry.type = 'button';
      item.retry.dataset.uploadRetry = '';
      item.retry.addEventListener('click', async () => {
        if (item.state === 'unknown') {
          if (!await refreshPhotos()) return;
          if (visiblePhotoIDs.has(item.receipt?.photo_id)) {
            item.state = 'accepted';
            item.message = '投稿已在管理列表核实。';
            show();
            return;
          }
          if (!window.confirm('列表已刷新。将重发完全相同的照片与请求键。服务端已受理时会返回原收据。继续？')) return;
        }
        run([item]);
      });
      row.append(details, item.retry);
      list.append(row);
      return item;
    }

    function reset() {
      inputs.images.value = '';
      list.replaceChildren();
      items = [];
      locked = false;
      batchActor = null;
      status.textContent = '';
      show();
    }

    inputs.images.addEventListener('change', () => {
      const files = Array.from(inputs.images.files);
      if (files.length > 9) {
        reset();
        status.textContent = '单批最多 9 张，请重新选择。';
        return;
      }
      list.replaceChildren();
      items = files.map(addItem);
      status.textContent = files.length ? '已选择 ' + files.length + ' 张。' : '';
      show();
    });

    clear.addEventListener('click', () => {
      if (items.some(item => item.state === 'unknown') &&
          !window.confirm('有照片的受理结果待核对。清空将丢失本批重试凭据，仍要清空？')) return;
      reset();
    });

    function payload(item) {
      const ids = catInput(item.cats.value.trim() || inputs.cats.value);
      const sighting = {batch_area: inputs.region.value || null};
      if (item.region.value !== 'inherit') sighting.area = item.region.value || null;
      return {
        ids, group: item.group.checked || ids.length > 1,
        caption: item.caption.value.trim(), sighting,
      };
    }

    function upload(item, actor) {
      const data = new FormData();
      data.append('image', item.file, item.file.name);
      data.append('cat_ids', item.payload.ids.join(','));
      data.append('group_photo', String(item.payload.group));
      data.append('caption', item.payload.caption);
      data.append('sighting', JSON.stringify(item.payload.sighting));
      return new Promise((resolve, reject) => {
        const xhr = new XMLHttpRequest();
        xhr.open('POST', new URL('api/photos/upload', root));
        xhr.timeout = 60000;
        xhr.setRequestHeader('X-NYNU-CSRF', actor.csrf);
        xhr.setRequestHeader('Idempotency-Key', item.key);
        xhr.upload.onprogress = event => {
          if (event.lengthComputable) {
            item.result.textContent = '上传中 · ' + Math.round(event.loaded * 100 / event.total) + '%';
          }
        };
        const uncertain = () => reject(new Error('未收到受理结果。可用原提交凭据核对并重试。'));
        xhr.onerror = xhr.ontimeout = xhr.onabort = uncertain;
        xhr.onload = () => {
          let body;
          try { body = JSON.parse(xhr.responseText); } catch {}
          if (xhr.status >= 200 && xhr.status < 300) {
            if (body?.photo_id) resolve(body);
            else uncertain();
          } else {
            reject(apiError(xhr.status, body, xhr.getResponseHeader('Retry-After')));
          }
        };
        xhr.send(data);
      });
    }

    async function attempt(item, actor) {
      for (let retry = 0; ; retry++) {
        try {
          item.state = 'sending';
          item.message = '';
          show();
          const receipt = await upload(item, actor);
          item.state = 'accepted';
          item.receipt = receipt;
          item.message = (receipt.deduplicated ? '已存在 · ' : '') + receipt.photo_id;
          refreshPhotos();
          return;
        } catch (error) {
          if (error.status === 429 || error.status === 503) {
            const delay = retryDelay(error.retryAfter, 1000 * 2 ** retry);
            if (retry < 2 && delay <= 5000) {
              item.message = '服务繁忙，稍后重试。';
              show();
              await new Promise(resolve => setTimeout(resolve, delay));
              continue;
            }
            blockedUntil = Date.now() + delay;
          }
          const ambiguous = !error.status || (error.status >= 500 && error.status !== 503);
          item.receipt = null;
          item.state = ambiguous ? 'unknown' : 'failed';
          item.message = ambiguous ? '受理结果待核对，先刷新列表核对后再安全重试。' : error.message;
          if (error.code === 'idempotency_conflict') {
            item.state = 'unknown';
            item.message = '提交凭据发生冲突，请按照片核对服务端记录。';
            item.valid = false;
          }
          if (item.state === 'failed') {
            item.key = null;
            item.payload = null;
          }
          return;
        }
      }
    }

    async function run(queue) {
      if (!enabled || running || !queue.length) return;
      if (Date.now() < blockedUntil) {
        status.textContent = '服务繁忙，约 ' + Math.ceil((blockedUntil - Date.now()) / 1000) + ' 秒后可继续。';
        return;
      }
      running = true;
      show();
      try {
        const actor = await session();
        if (batchActor && batchActor !== actor.username) throw new Error('登录账号已切换，请切回原账号后继续。');
        batchActor = actor.username;
        locked = true;
        show();
        for (const item of queue) {
          if (!item.valid || Date.now() < blockedUntil) break;
          if (!item.payload) {
            try {
              item.payload = payload(item);
              item.key = crypto.randomUUID();
            } catch (error) {
              item.payload = null;
              item.state = 'failed';
              item.message = error.message;
              show();
              continue;
            }
          }
          await attempt(item, actor);
          show();
        }
        const count = state => items.filter(item => item.state === state).length;
        const wait = Math.ceil((blockedUntil - Date.now()) / 1000);
        status.textContent = count('accepted') + ' 张已受理 · ' + count('failed') + ' 张失败 · ' +
          count('unknown') + ' 张待核对 · ' + count('queued') + ' 张待上传' +
          (wait > 0 ? '。约 ' + wait + ' 秒后可继续。' : '。');
      } catch (error) {
        status.textContent = error.message;
      } finally {
        running = false;
        show();
      }
    }

    form.addEventListener('submit', event => {
      event.preventDefault();
      run(items.filter(item => item.state === 'queued'));
    });

    return supported => {
      section.hidden = false;
      enabled = supported && typeof crypto.randomUUID === 'function';
      status.textContent = enabled ? '' : '当前环境不支持带重试凭据的批量上传。';
      show();
    };
  }


  function showSighting(value) {
    if (!value) return '暂无结构化目击信息。';
    const bits = [
      '区域 ' + (areas.get(value.area) || '未知'),
      '时间 ' + (value.captured_at || '未知'),
      '纬度 ' + (value.latitude ?? '未知'),
      '经度 ' + (value.longitude ?? '未知'),
      '精度 ' + (value.accuracy_m == null ? '未知' : value.accuracy_m + ' 米'),
      '位置来源 ' + (value.location_source || '未知'),
      '区域来源 ' + (value.area_source || '未知'),
    ];
    return bits.join(' · ');
  }

  function captureRows() {
    return all('[data-photo-id]').map(row => {
      const id = row.dataset.photoId;
      return {
        id,
        expanded: !!find('details[data-photo-sighting]', row)?.open,
        checked: all('input[type=checkbox]', row).map(input => input.checked),
        values: all('input:not([type=checkbox]), textarea, select', row).map(input => input.value),
        scrollTop: window.scrollY,
      };
    });
  }

  function photoCard(photo, tag, active) {
    const row = element('li', null, 'feedback-entry cat-photo-row');
    row.dataset.photoId = photo.photo_id;
    const image = element('img', null, 'thumb');
    image.src = new URL(photo.thumb_url, root).href;
    image.alt = '照片缩略图';
    image.loading = 'lazy';
    row.append(image);
    const content = element('div', null, 'cat-photo-content');
    const summary = element('div');
    const cats = Array.isArray(photo.tag_cat_names) && photo.tag_cat_names.length
      ? photo.tag_cat_names.join('、')
      : (photo.cat_name || photo.cat_id || '未知猫咪');
    summary.append(element('strong', cats));
    summary.append(element('p', '猫咪编号 ' + (photo.cat_id || '未知') + ' · ' +
      (photo.created_at || '未知提交时间') + ' · ' + (statusLabels[photo.status] || photo.status)));
    summary.append(element('p', '照片 ' + photo.photo_id + ' · ' + (photo.caption || '无说明')));
    content.append(summary);
    const actions = element('div', null, 'actions');
    if (active) {
      for (const [action, label] of [['approve', '通过并公开'], ['reject', '驳回']]) {
        const button = element('button', label, action === 'reject' ? 'quiet' : '');
        button.type = 'button';
        button.dataset.photoAction = action;
        actions.append(button);
      }
    } else if (photo.status === 'rejected') {
      const button = element('button', '恢复到待审', 'quiet');
      button.type = 'button';
      button.dataset.photoAction = 'restore';
      actions.append(button);
    } else if (photo.status === 'approved') {
      const button = element('button', '整张删除（不可恢复）', 'danger');
      button.type = 'button';
      button.dataset.photoAction = 'delete';
      actions.append(button);
    }
    content.append(actions);
    const details = element('details');
    details.dataset.photoSighting = '';
    details.append(element('summary', '详细目击信息与猫咪归属'));
    const information = element('div', null, 'cat-detail-grid');
    const info = element('p', showSighting(photo.sighting));
    info.dataset.sighting = '';
    information.append(info);

    const area = areaOptions(element('select'));
    area.add(new Option('未知区域', ''), 0);
    area.value = photo.sighting?.area || '';
    area.dataset.sightingArea = '';
    const areaForm = element('div', null, 'cat-detail-edit');
    areaForm.append(labelled('区域修正（仅改区域）', area));
    const updateArea = element('button', '保存区域', 'quiet');
    updateArea.type = 'button';
    updateArea.dataset.areaSave = '';
    areaForm.append(updateArea);

    const ids = element('input');
    ids.type = 'text';
    ids.value = (photo.tag_cat_ids || []).join(',');
    ids.dataset.tagIds = '';
    ids.addEventListener('change', () => {
      const prior = primary.value;
      primary.replaceChildren(...ids.value.split(/[,，]/).map(id => id.trim()).filter(Boolean).map(id => new Option(id, id)));
      if (Array.from(primary.options).some(option => option.value === prior)) primary.value = prior;
    });
    const primary = element('select');
    for (const id of (photo.tag_cat_ids || [])) primary.add(new Option(id, id));
    if (!Array.from(primary.options).some(option => option.value === photo.cat_id)) {
      primary.add(new Option(photo.cat_id || '未知', photo.cat_id || ''));
    }
    primary.value = photo.cat_id || '';
    primary.dataset.primaryCat = '';
    const group = element('input');
    group.type = 'checkbox';
    group.checked = !!photo.group_photo;
    group.dataset.groupPhoto = '';
    const tagForm = element('div', null, 'cat-detail-edit');
    tagForm.append(labelled('关联猫咪编号（逗号分隔）', ids));
    tagForm.append(labelled('主归属', primary));
    const groupLabel = element('label', null, 'cat-check');
    groupLabel.append(group, '合照');
    tagForm.append(groupLabel);
    const saveTags = element('button', '保存猫咪归属', 'quiet');
    saveTags.type = 'button';
    saveTags.dataset.tagsSave = '';
    tagForm.append(saveTags);

    const json = element('pre', JSON.stringify(photo.sighting || null, null, 2), 'cat-json');
    information.append(areaForm, tagForm, json);
    details.append(information);
    content.append(details);
    row.append(content);
    const prior = activeRows.get(photo.photo_id);
    if (prior) {
      details.open = prior.expanded;
      const inputs = all('input:not([type=checkbox]), textarea, select', row);
      inputs.forEach((input, index) => {
        if (prior.values[index] !== undefined) input.value = prior.values[index];
      });
      all('input[type=checkbox]', row).forEach((input, index) => {
        if (prior.checked[index] !== undefined) input.checked = prior.checked[index];
      });
    }
    return row;
  }

  const activeRows = new Map();
  let visiblePhotoIDs = new Set();
  const sectionState = [
    {key: 'pending', status: 'pending'},
    {key: 'flagged', status: 'pending'},
    {key: 'approved', status: 'approved'},
    {key: 'rejected', status: 'rejected'},
  ];
  let cursor = '';
  let reviewPollingSupported = false;
  let photoRefresh;
  let photoTotals;
  let timer = 0;
  let pollBackoff = 15000;
  let uploadingSupported = false;

  function renderPhotoTotals() {
    find('[data-photo-counts]').textContent = '共 ' + (photoTotals.get('pending') || 0) +
      ' 张待审 · ' + (photoTotals.get('approved') || 0) + ' 张已公开 · ' +
      (photoTotals.get('rejected') || 0) + ' 张驳回';
  }

  async function loadPhotos() {
    const active = captureRows();
    for (const state of active) activeRows.set(state.id, state);
    const results = await Promise.all(sectionState.map(async section => {
      const query = new URLSearchParams({status: section.status, page: '1', page_size: '100'});
      if (filter) query.set('cat_id', filter);
      return request('photos?' + query.toString());
    }));
    const initialReview = results.find(result => typeof result.review_cursor === 'string');
    if (initialReview) {
      reviewPollingSupported = true;
      cursor = initialReview.review_cursor;
    }
    visiblePhotoIDs = new Set();
    const unique = new Map();
    for (const result of results) {
      for (const photo of result.items || []) unique.set(photo.photo_id, photo);
    }
    const photos = Array.from(unique.values());
    for (let index = 0; index < sectionState.length; index++) {
      const section = sectionState[index];
      const card = find('[data-photo-section="' + section.key + '"]');
      const list = find('[data-photo-list]', card);
      const empty = find('[data-photo-empty]', card);
      let rows = photos.filter(photo => photo.status === section.status);
      if (section.key === 'flagged') {
        rows = rows.filter(photo => photo.group_photo || photo.unknown_cats);
      } else if (section.key === 'pending') {
        rows = rows.filter(photo => !photo.group_photo && !photo.unknown_cats);
      }
      rows = rows.slice(0, section.key === 'pending' ? 50 : 30);
      for (const photo of rows) visiblePhotoIDs.add(photo.photo_id);
      list.replaceChildren(...rows.map(photo => photoCard(photo, false, section.status === 'pending')));
      empty.hidden = rows.length > 0;
    }
    photoTotals = new Map(sectionState.map((item, index) => [item.status, results[index].total || 0]));
    renderPhotoTotals();
    window.scrollTo({top: active[0]?.scrollTop ?? window.scrollY});
  }

  async function refreshPhotos({afterCurrent = false, saved = ''} = {}) {
    // A read started before a write completed can still contain the old status.
    while (afterCurrent && photoRefresh) await photoRefresh.catch(() => {});
    if (!photoRefresh) photoRefresh = loadPhotos().finally(() => { photoRefresh = null; });
    try {
      await photoRefresh;
      return true;
    } catch (error) {
      notice.textContent = saved + '列表刷新失败：' + error.message + '。请点击“刷新照片列表”重试。';
      return false;
    }
  }

  function removeDeletedPhoto(id) {
    const approved = find('[data-photo-section="approved"]');
    const rows = all('[data-photo-id]', approved);
    const row = rows.find(item => item.dataset.photoId === id);
    if (!row) return;
    row.remove();
    activeRows.delete(id);
    visiblePhotoIDs.delete(id);
    find('[data-photo-empty]', approved).hidden = rows.length > 1;
    if (photoTotals) {
      photoTotals.set('approved', Math.max(0, (photoTotals.get('approved') || 0) - 1));
      renderPhotoTotals();
    }
  }

  async function review(action, id, button) {
    const actionLabel = {approve: '通过', reject: '驳回', restore: '恢复', delete: '永久删除'}[action];
    button.disabled = true;
    try {
      const payload = {action};
      if (action === 'delete') payload.confirm = 'PERMANENT_DELETE';
      await write(photoPath(id) + '/action', 'POST', payload);
    } catch (error) {
      notice.textContent = actionLabel + '请求失败：' + error.message;
      if (error.status >= 500 || !error.status) {
        notice.textContent += ' 请刷新列表核对结果后再操作。';
      }
      button.disabled = false;
      return;
    }
    if (await refreshPhotos({afterCurrent: true, saved: actionLabel + '已成功，但'})) {
      notice.textContent = actionLabel + '成功，列表已刷新。';
    } else if (action === 'delete') {
      removeDeletedPhoto(id);
    } else {
      for (const row of all('[data-photo-id]')) {
        if (row.dataset.photoId !== id) continue;
        for (const actionButton of all('button[data-photo-action]', row)) actionButton.disabled = true;
      }
    }
  }

  async function saveArea(row) {
    const area = find('[data-sighting-area]', row).value || null;
    const button = find('[data-area-save]', row);
    button.disabled = true;
    try {
      const result = await write(photoPath(row.dataset.photoId) + '/sighting', 'PATCH', {area});
      const details = find('[data-photo-sighting]', row);
      find('[data-sighting]', row).textContent = showSighting(result.sighting);
      find('pre.cat-json', details).textContent = JSON.stringify(result.sighting || null, null, 2);
      if (await refreshPhotos({afterCurrent: true, saved: '区域已更新，但'})) {
        notice.textContent = '区域已更新，其他目击字段已保留。';
      }
    } catch (error) {
      notice.textContent = '区域修正未确认：' + error.message + '。核对照片明细后再编辑。';
    } finally {
      button.disabled = false;
    }
  }

  async function saveTags(row) {
    const ids = catInput(find('[data-tag-ids]', row).value);
    const primary = find('[data-primary-cat]', row).value;
    if (!ids.includes(primary)) throw new Error('主归属必须是关联猫咪之一。');
    const button = find('[data-tags-save]', row);
    button.disabled = true;
    try {
      await write(photoPath(row.dataset.photoId) + '/tags', 'POST', {
        cat_ids: ids, primary_cat_id: primary, group_photo: find('[data-group-photo]', row).checked,
      });
      if (await refreshPhotos({afterCurrent: true, saved: '猫咪归属已保存，但'})) {
        notice.textContent = filter && !ids.includes(filter) && !visiblePhotoIDs.has(row.dataset.photoId)
          ? '猫咪归属已保存。该投稿已离开当前猫咪筛选，清除筛选或切换猫咪后可继续查看。'
          : '猫咪归属已更新。';
      }
    } finally {
      button.disabled = false;
    }
  }

  async function inspectPhoto(row) {
    const details = find('[data-photo-sighting]', row);
    if (!details) return;
    details.hidden = false;
    try {
      const data = await request(photoPath(row.dataset.photoId));
      if (!row.isConnected) return;
      const photo = data.photo || {};
      const text = showSighting(photo.sighting);
      find('[data-sighting]', row).textContent = text;
      const area = find('[data-sighting-area]', row);
      area.value = photo.sighting?.area || '';
      find('pre.cat-json', details).textContent = JSON.stringify(photo.sighting || null, null, 2);
      details.open = true;
    } catch (error) {
      notice.textContent = error.message;
      details.open = true;
    }
  }

  async function sightings() {
    const section = find('[data-cat-sightings]');
    const status = find('[data-sighting-status]');
    const list = find('[data-sighting-list]');
    const more = find('[data-sighting-more]');
    if (!filter) {
      status.textContent = '请先按猫咪编号筛选照片，再打开该猫目击记录。';
      return;
    }
    const pageNumber = section.dataset.loaded ? Number(section.dataset.page || 1) + 1 : 1;
    try {
      const data = await request('cats/' + encodeURIComponent(filter) +
        '/sightings?page=' + pageNumber + '&page_size=20');
      section.hidden = false;
      find('[data-sighting-cat]').textContent = '猫咪编号 ' + filter + ' · 共 ' + data.total + ' 条照片目击';
      section.dataset.loaded = 'true';
      section.dataset.page = String(data.page);
      const fragment = document.createDocumentFragment();
      for (const item of data.items || []) {
        const entry = element('li', null, 'feedback-entry');
        entry.append(element('strong', item.status || '照片'), element('p', item.photo_id));
        entry.append(element('p', showSighting(item.sighting)));
        fragment.append(entry);
      }
      if (pageNumber === 1) list.replaceChildren(fragment);
      else list.append(fragment);
      more.hidden = data.page * data.page_size >= data.total;
      status.textContent = data.items?.length ? '' : '没有目击记录。';
    } catch (error) {
      status.textContent = '暂时无法加载目击记录：' + error.message;
    }
  }

  const uploadEnabled = setupUpload();
  const controls = find('[data-review-controls]');
  controls.hidden = false;
  page.addEventListener('click', event => {
    const target = event.target.closest('button');
    if (!target || !page.contains(target)) return;
    const row = target.closest('[data-photo-id]');
    if (target.dataset.photoAction) {
      if (target.dataset.photoAction === 'reject' && !window.confirm('确认驳回这张照片？')) return;
      if (target.dataset.photoAction === 'restore' && !window.confirm('确认恢复该照片？')) return;
      if (target.dataset.photoAction === 'delete' && !window.confirm('确认永久删除这张照片？此操作无法撤销。')) return;
      review(target.dataset.photoAction, row.dataset.photoId, target);
    }
    if (target.dataset.areaSave !== undefined) saveArea(row);
    if (target.dataset.tagsSave !== undefined) {
      saveTags(row).catch(error => { notice.textContent = error.message; });
    }
    if (target.dataset.sightingOpen !== undefined) sightings();
    if (target.dataset.sightingMore !== undefined) sightings();
    if (target.dataset.photoRefresh !== undefined) {
      refreshPhotos().then(refreshed => {
        if (refreshed) notice.textContent = '照片列表已刷新。';
      });
    }
  });

  page.addEventListener('toggle', event => {
    if (event.target.matches('details[data-photo-sighting]') && event.target.open) {
      inspectPhoto(event.target.closest('[data-photo-id]'));
    }
  }, true);

  async function establishCapabilities() {
    try {
      const capabilities = await request('capabilities');
      uploadingSupported = capabilities.photo_upload_idempotency === true;
      uploadEnabled(uploadingSupported);
      if (!uploadingSupported) {
        notice.textContent = '服务端尚未确认安全重试能力。批量上传已停用，旧审核表单仍可使用。';
      }
    } catch (error) {
      uploadEnabled(false);
      notice.textContent = '无法读取管理能力，批量上传已停用。' + error.message;
    }
  }

  async function poll() {
    if (document.hidden || !reviewPollingSupported || photoRefresh) { schedule(15000); return; }
    try {
      const query = new URLSearchParams({page: '1', page_size: '1'});
      if (cursor) query.set('review_since', cursor);
      const data = await request('photos?' + query.toString());
      if (data.review_cursor) cursor = data.review_cursor;
      if (data.new_pending > 0) {
        notice.textContent = '新增 ' + data.new_pending + ' 张待审照片。刷新列表查看。';
      }
      pollBackoff = 15000;
    } catch (error) {
      pollBackoff = Math.min(120000, Math.max(15000, pollBackoff * 2));
      notice.textContent = '新增检查暂不可用，将稍后重试。';
    } finally {
      schedule(pollBackoff);
    }
  }

  function schedule(delay) {
    window.clearTimeout(timer);
    if (!document.hidden) timer = window.setTimeout(poll, delay);
  }

  document.addEventListener('visibilitychange', () => {
    window.clearTimeout(timer);
    if (!document.hidden) {
      pollBackoff = 15000;
      poll();
    }
  });
    establishCapabilities().then(async () => {
      await refreshPhotos();
      schedule(15000);
    });

  const catSection = find('[data-cat-sightings]');
  if (filter) {
    catSection.hidden = false;
    find('[data-sighting-cat]').textContent = '猫咪编号 ' + filter;
    find('[data-sighting-open]').focus({preventScroll: true});
  }
})();
