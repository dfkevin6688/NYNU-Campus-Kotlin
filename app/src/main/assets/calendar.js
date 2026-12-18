"use strict";
// UTC day numbers represent civil dates in Asia/Shanghai, independent of the phone time zone.
const DAY = 86400000;
function dayNumber(iso) {
  return Date.parse(iso.slice(0, 10) + "T00:00:00Z") / DAY;
}
const campusDate = () => new Date();
function zhDate(d = campusDate()) {
  return new Intl.DateTimeFormat("sv-SE", {
    timeZone: "Asia/Shanghai",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(d);
}
function clockMinutes() {
  const t = new Intl.DateTimeFormat("en-GB", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  }).format(campusDate());
  return asMinutes(t);
}
function asMinutes(t) {
  const [h, m] = t.split(":").map(Number);
  return h * 60 + m;
}
function termStart(iso) {
  const n = dayNumber(iso);
  for (const start of ["2026-09-07", "2027-02-22"]) {
    const gap = n - dayNumber(start);
    if (gap >= 0 && gap < 140) return start;
  }
  return null;
}
function semesterWeek(iso) {
  const start = termStart(iso);
  return start ? Math.floor((dayNumber(iso) - dayNumber(start)) / 7) + 1 : null;
}
function dateInWeek(start, w, d) {
  return new Date((dayNumber(start) + (w - 1) * 7 + d - 1) * DAY)
    .toISOString()
    .slice(0, 10);
}
function summer(iso) {
  const md = iso.slice(5);
  return md >= "05-01" && md < "10-01";
}
const periods = [
  { lo: 1, hi: 1, w: "08:00–08:45", s: "08:00–08:45" },
  { lo: 2, hi: 2, w: "08:55–09:40", s: "08:55–09:40" },
  { lo: 3, hi: 3, w: "10:00–10:45", s: "10:00–10:45" },
  { lo: 4, hi: 4, w: "10:55–11:40", s: "10:55–11:40" },
  { lo: 5, hi: 6, w: "14:20–15:50", s: "15:00–16:30" },
  { lo: 7, hi: 8, w: "16:10–17:40", s: "16:50–18:20" },
  { lo: 9, hi: 10, w: "19:00–20:30", s: "19:30–21:00" },
];
// Use the portal's individual bells when their duration and boundaries match
// the published double period. Translate that split to the selected season.
function schoolBell(slot, group, key, slots) {
  const span = group[key].split("–");
  if (group.lo === group.hi) return { from: span[0], to: span[1], exact: true };
  const first = slots[group.lo - 1]?.split("–"),
    second = slots[group.hi - 1]?.split("–");
  if (
    first &&
    second &&
    first[1] === second[0] &&
    asMinutes(second[1]) - asMinutes(first[0]) ===
      asMinutes(span[1]) - asMinutes(span[0]) &&
    asMinutes(first[1]) > asMinutes(first[0]) &&
    asMinutes(second[1]) > asMinutes(second[0])
  ) {
    const minutes =
      asMinutes(span[0]) + asMinutes(first[1]) - asMinutes(first[0]);
    const middle =
      String(Math.floor(minutes / 60)).padStart(2, "0") +
      ":" +
      String(minutes % 60).padStart(2, "0");
    return {
      from: slot === group.lo ? span[0] : middle,
      to: slot === group.hi ? span[1] : middle,
      exact: true,
    };
  }
  return { from: span[0], to: span[1], exact: false };
}
function periodRange(slot, length, iso, portalSlots = []) {
  const last = slot + length - 1,
    firstGroup = periods.find((p) => p.lo <= slot && slot <= p.hi),
    lastGroup = periods.find((p) => p.lo <= last && last <= p.hi);
  if (firstGroup && lastGroup) {
    const key = summer(iso) ? "s" : "w";
    const first = schoolBell(slot, firstGroup, key, portalSlots);
    const final = schoolBell(last, lastGroup, key, portalSlots);
    const start = first.from,
      end = final.to;
    const exact =
      (first.exact || slot === firstGroup.lo) &&
      (final.exact || last === lastGroup.hi);
    return {
      start,
      end,
      exact,
      label: start + "–" + end + (exact ? "" : "（所属时段）"),
    };
  }
  const from = portalSlots[slot - 1],
    to = portalSlots[last - 1];
  if (from && to) {
    const start = from.split("–")[0],
      end = to.split("–")[1];
    return { start, end, exact: true, label: start + "–" + end + "（门户）" };
  }
  return { start: "", end: "", exact: false, label: "时间待确认" };
}

const schoolSlots = [
  "08:00–08:45",
  "08:55–09:50",
  "10:00–10:45",
  "10:55–11:40",
  "15:00–15:45",
  "15:45–16:30",
  "16:50–17:35",
  "17:35–18:20",
  "19:30–20:15",
  "20:15–21:00",
  "19:40–21:10",
];
