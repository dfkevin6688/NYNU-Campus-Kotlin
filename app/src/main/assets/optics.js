"use strict";
// Refract the shared wallpaper through rounded panes. Measuring in viewport
// coordinates keeps ribbons continuous across adjacent panes and when scrolling.
(() => {
  const wall = document.getElementById("glass-wall");
  const selector = ".hero,dialog[open]";
  let scheduled = false;
  function requestPaint() {
    if (scheduled || document.hidden || !wall.complete || !wall.naturalWidth ||
        !document.querySelector(selector)) return;
    scheduled = true;
    requestAnimationFrame(() => {
      scheduled = false;
      if (!document.hidden) paint();
    });
  }
  function paint() {
    const vw = document.documentElement.clientWidth,
      vh = window.innerHeight;
    const scale = Math.max(vw / wall.naturalWidth, vh / wall.naturalHeight);
    const iw = wall.naturalWidth * scale,
      ih = wall.naturalHeight * scale;
    for (const el of document.querySelectorAll(selector)) {
      const r = el.getBoundingClientRect();
      if (r.width < 4 || r.height < 4 || r.bottom < 0 || r.top > vh) continue;
      let lens = el.querySelector(":scope > .glass-lens");
      if (!lens) {
        lens = document.createElement("canvas");
        lens.className = "glass-lens";
        lens.setAttribute("aria-hidden", "true");
        el.prepend(lens);
      }
      const key = [r.x, r.y, r.width, r.height, vw, vh].map(Math.round).join(",");
      if (lens.dataset.geometry === key) continue;
      lens.dataset.geometry = key;
      const w = r.width,
        h = r.height,
        density = Math.min(1.2, devicePixelRatio, 750 / Math.max(w, h));
      lens.width = Math.max(1, Math.round(w * density));
      lens.height = Math.max(1, Math.round(h * density));
      const ctx = lens.getContext("2d");
      ctx.scale(lens.width / w, lens.height / h);
      const radius = Math.min(
        parseFloat(getComputedStyle(el).borderTopLeftRadius) || 20,
        w / 2,
        h / 2,
      );
      const bevel = Math.min(10, radius * 0.65);
      function pane(inset, zoom) {
        ctx.save();
        ctx.beginPath();
        if (ctx.roundRect)
          ctx.roundRect(
            inset,
            inset,
            w - inset * 2,
            h - inset * 2,
            Math.max(1, radius - inset),
          );
        else ctx.rect(inset, inset, w - inset * 2, h - inset * 2);
        ctx.clip();
        const ox = (vw - iw) / 2 - r.x,
          oy = (vh - ih) / 2 - r.y;
        ctx.drawImage(
          wall,
          (ox - w / 2) * zoom + w / 2,
          (oy - h / 2) * zoom + h / 2,
          iw * zoom,
          ih * zoom,
        );
        ctx.restore();
      }
      for (let i = 0; i <= 3; i++) {
        const t = i / 3;
        pane(bevel * t, 1.035 + 0.4 * (1 - t) * (1 - t));
      }
    }
  }
  wall.addEventListener("load", requestPaint);
  addEventListener("resize", requestPaint);
  document.addEventListener("visibilitychange", requestPaint);
  const surfaces = new MutationObserver(requestPaint);
  for (const id of ["main", "sheet"]) surfaces.observe(document.getElementById(id), {childList:true});
  surfaces.observe(document.getElementById("dialog"), {attributes:true, attributeFilter:["open"]});
  requestPaint();
})();
