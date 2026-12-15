// NOEMA doctor dashboard: plain JavaScript, served by the backend at /doctor.
// Patients sorted by who needs attention; one baby's alerts, medicines (approve / edit / stop:
// the nanny's phone updates within seconds), growth, vaccines, milestones, trends and the report.

const $main = document.getElementById("main");
const api = {
  token: sessionStorage.getItem("noema_token"),
  async call(method, path, body) {
    const r = await fetch(path, {
      method, headers: { ...(this.token ? { Authorization: "Bearer " + this.token } : {}), ...(body ? { "Content-Type": "application/json" } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
    if (r.status === 401) { logout(); throw new Error("Please sign in again."); }
    const text = await r.text();
    const data = text ? (text.startsWith("{") || text.startsWith("[") ? JSON.parse(text) : text) : null;
    if (!r.ok) throw new Error((data && data.detail && (typeof data.detail === "string" ? data.detail : JSON.stringify(data.detail))) || `Error ${r.status}`);
    return data;
  },
  get(p) { return this.call("GET", p); }, post(p, b) { return this.call("POST", p, b || {}); },
  put(p, b) { return this.call("PUT", p, b); }, del(p) { return this.call("DELETE", p); },
};

const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const time = (iso) => iso ? new Date(iso).toLocaleString([], { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }) : "";
const LEVEL = { attention: "Needs attention", soon: "Check soon", stable: "Stable" };
function toast(msg) {
  const t = document.getElementById("toast");
  t.textContent = msg; t.style.display = "block";
  clearTimeout(toast.h); toast.h = setTimeout(() => (t.style.display = "none"), 3500);
}
function logout() { sessionStorage.removeItem("noema_token"); api.token = null; location.hash = "#/login"; }

// ------------------------------------------------------------------ router

let cleanup = () => {};
async function route() {
  cleanup(); cleanup = () => {};
  const parts = location.hash.replace(/^#\/?/, "").split("/");
  if (!api.token && parts[0] !== "login") return (location.hash = "#/login");
  document.getElementById("who").innerHTML = api.token ? `<button id="out">Sign out</button>` : "";
  document.getElementById("out")?.addEventListener("click", logout);
  try {
    if (parts[0] === "login") return renderLogin();
    if (parts[0] === "baby") return await renderBaby(parts[1], parts[2] || "overview");
    return await renderPatients();
  } catch (e) {
    $main.innerHTML = `<div class="card"><h1>Something went wrong</h1><p>${esc(e.message)}</p><a href="#/">Back to patients</a></div>`;
  }
}
window.addEventListener("hashchange", route);

// ------------------------------------------------------------------ login

function renderLogin() {
  document.title = "NOEMA · Doctor sign in";
  $main.innerHTML = `
    <div class="card" style="max-width:420px;margin:40px auto">
      <h1>Sign in</h1><p class="muted">For doctors linked to NOEMA families.</p>
      <form id="f" class="form" style="grid-template-columns:1fr">
        <label>Email <input name="email" type="email" autocomplete="username" required></label>
        <label>Password <input name="password" type="password" autocomplete="current-password" required></label>
        <button class="primary" type="submit">Sign in</button>
        <p id="err" role="alert" class="allergy"></p>
      </form>
    </div>`;
  document.getElementById("f").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const f = new FormData(ev.target);
    try {
      const r = await api.post("/v1/auth/login", { email: f.get("email"), password: f.get("password") });
      api.token = r.token; sessionStorage.setItem("noema_token", r.token); location.hash = "#/";
    } catch (e) { document.getElementById("err").textContent = e.message; }
  });
}

// ------------------------------------------------------------------ patients

async function renderPatients() {
  document.title = "NOEMA · Patients";
  const draw = async () => {
    const list = await api.get("/v1/doctor/patients");
    $main.innerHTML = `
      <div class="row spread"><h1>Your patients</h1><span class="small">Most in need of attention first · updates every 30 s</span></div>
      ${list.length ? "" : `<div class="card">No babies are linked to you yet. Parents add you from the NOEMA app (Family → add doctor).</div>`}
      <div class="grid" style="margin-top:12px">${list.map((p) => `
        <a class="card patient ${p.level}" href="#/baby/${p.id}">
          <div class="row spread"><h2 style="margin:0">${esc(p.name)}</h2><span class="badge b-${p.level}">${LEVEL[p.level]}</span></div>
          <div class="muted">${esc(p.age)}${p.sex ? " · " + esc(p.sex) : ""}${p.weight_kg ? ` · ${p.weight_kg} kg` : ""} · Parents: ${esc(p.parents.join(", ") || "-")}</div>
          ${p.reasons.length ? `<ul class="reasons">${p.reasons.slice(0, 4).map((r) => `<li class="b-${r.level}">${esc(r.text)}</li>`).join("")}</ul>`
                             : `<p class="small">Nothing needs attention.</p>`}
          <div class="small">${p.monitor_last_seen ? "Room monitor last seen " + time(p.monitor_last_seen) : "No room monitor data"}</div>
        </a>`).join("")}</div>`;
  };
  await draw();
  const t = setInterval(() => draw().catch(() => {}), 30000);
  cleanup = () => clearInterval(t);
}

// ------------------------------------------------------------------ one baby

const TABS = [["overview", "Overview"], ["medicines", "Medicines"], ["growth", "Growth"], ["vaccines", "Vaccines"], ["milestones", "Milestones"]];

async function renderBaby(id, tab) {
  const s = await api.get(`/v1/babies/${id}/doctor-summary`);
  const b = s.baby, prof = s.profile;
  document.title = `NOEMA · ${b.name}`;
  const hospital = encodeURIComponent("children's hospital near " + (prof.hospital || "me"));
  $main.innerHTML = `
    <a href="#/">← All patients</a>
    <div class="row spread" style="margin-top:8px">
      <div><h1>${esc(b.name)} <span class="badge b-${s.attention.level}">${LEVEL[s.attention.level]}</span></h1>
        <div class="muted">${esc(b.age)} · born ${esc(b.date_of_birth)}${b.sex ? " · " + esc(b.sex) : ""}${b.weight_kg ? ` · ${b.weight_kg} kg` : ""}
          · Blood group ${esc(prof.blood_group || "not recorded")}</div>
        <div>Allergies: ${prof.allergies.length ? `<span class="allergy">${esc(prof.allergies.join(", "))}</span>` : "none recorded"}
          ${prof.conditions.length ? ` · Conditions: ${esc(prof.conditions.join(", "))}` : ""}</div>
      </div>
      <div class="row">
        <a class="btn primary" href="#" id="rep7">Report: 7 days (PDF)</a>
        <a class="btn" href="#" id="rep30">30 days</a>
        <button id="share">Copy share link</button>
        <a class="btn" target="_blank" rel="noopener" href="https://www.google.com/maps/search/${hospital}">Nearest children's hospital</a>
      </div>
    </div>
    <nav class="tabs" aria-label="Sections">${TABS.map(([k, l]) => `<a href="#/baby/${id}/${k}" ${k === tab ? 'aria-current="page"' : ""}>${l}</a>`).join("")}</nav>
    <section id="tab" aria-live="polite"></section>`;
  const openReport = async (days) => {
    const r = await fetch(`/v1/babies/${id}/report.pdf?days=${days}`, { headers: { Authorization: "Bearer " + api.token } });
    if (!r.ok) return toast("Could not make the report.");
    window.open(URL.createObjectURL(await r.blob()), "_blank");
  };
  document.getElementById("rep7").onclick = (e) => { e.preventDefault(); openReport(7); };
  document.getElementById("rep30").onclick = (e) => { e.preventDefault(); openReport(30); };
  document.getElementById("share").onclick = async () => {
    const r = await api.post(`/v1/babies/${id}/report/share`, { days: 7 });
    await navigator.clipboard?.writeText(r.url).catch(() => {});
    toast("Report link copied (valid 7 days).");
  };
  const el = document.getElementById("tab");
  const draw = async () => {
    if (tab === "medicines") await tabMedicines(el, id);
    else if (tab === "growth") await tabGrowth(el, id);
    else if (tab === "vaccines") await tabVaccines(el, id);
    else if (tab === "milestones") await tabMilestones(el, id);
    else await tabOverview(el, id, await api.get(`/v1/babies/${id}/doctor-summary`));
  };
  await draw();
  // Live: redraw when the family logs something or an alert arrives.
  const ws = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws/app?token=${api.token}&baby_id=${id}`);
  let pending = null;
  ws.onmessage = (m) => {
    const t = JSON.parse(m.data).type;
    if (["alert", "alert_update", "care_log", "notice"].includes(t) && !document.querySelector("dialog[open]")) {
      clearTimeout(pending); pending = setTimeout(() => draw().catch(() => {}), 800);
    }
  };
  cleanup = () => { ws.close(); clearTimeout(pending); };
}

// ---- overview

async function tabOverview(el, id, s) {
  const [t, cp] = await Promise.all([api.get(`/v1/babies/${id}/trends?days=30`),
    api.get(`/v1/babies/${id}/cry-patterns?days=14`).catch(() => null)]);
  el.innerHTML = `
    <div class="grid">
      <div class="card"><h2 style="margin-top:0">Why it's here</h2>
        ${s.attention.reasons.length ? `<ul class="reasons">${s.attention.reasons.map((r) => `<li class="b-${r.level}">${esc(r.text)}</li>`).join("")}</ul>` : "<p>Nothing needs attention.</p>"}
      </div>
      <div class="card"><h2 style="margin-top:0">Temperature and symptoms (14 days)</h2>
        ${s.health_logs.length ? `<table><tr><th>When</th><th>What</th></tr>${s.health_logs.slice(0, 12).map((h) => `<tr><td>${time(h.ts)}</td><td>${
          h.kind === "temperature" ? `<b class="${h.celsius >= 38 ? "allergy" : ""}">${h.celsius} °C</b> (${esc(h.method)})` : esc(h.symptom.replaceAll("_", " "))
        }${h.photo_id ? ` · <a href="#" data-photo="${h.photo_id}">photo</a>` : ""}${h.note ? " · " + esc(h.note) : ""}</td></tr>`).join("")}</table>` : "<p>None logged.</p>"}
      </div>
    </div>
    <h2>Last 30 days</h2>
    <div class="grid">
      <div class="card"><h3>Sleep (hours a day)</h3>${barChart(t.days, "sleep_h", "#3c6ea0", "h")}</div>
      <div class="card"><h3>Crying (minutes a day)</h3>${barChart(t.days, "cry_min", "#f28c28", "min")}</div>
      <div class="card"><h3>Highest temperature (°C)</h3>${barChart(t.days, "temp_max", "#b3261e", "°C", 35)}</div>
      <div class="card"><h3>Wet diapers a day</h3>${barChart(t.days, "wet", "#1e6b34", "")}</div>
    </div>
    ${cp ? cryPatterns(cp) : ""}
    <h2>Alerts (14 days)</h2>
    <div class="card">${s.alerts.length ? `<table><tr><th>When</th><th>Level</th><th>Alert</th><th>Status</th></tr>${s.alerts.map((a) =>
      `<tr><td>${time(a.ts)}</td><td><span class="badge b-${a.severity}">${a.severity}</span></td><td><b>${esc(a.title)}</b><br><span class="small">${esc(a.message)}</span></td><td>${esc(a.status)}</td></tr>`).join("")}</table>` : "<p>No alerts.</p>"}</div>`;
  el.querySelectorAll("[data-photo]").forEach((a) => a.addEventListener("click", async (e) => {
    e.preventDefault();
    const r = await fetch(`/v1/babies/${id}/photos/${a.dataset.photo}`, { headers: { Authorization: "Bearer " + api.token } });
    if (r.ok) window.open(URL.createObjectURL(await r.blob()), "_blank");
  }));
}

const REASON = { hungry: ["Hungry", "#f28c28"], tired: ["Tired", "#3f4a9e"], discomfort: ["Discomfort", "#7a5900"],
  pain: ["Pain", "#b3261e"], attention: ["Wants company", "#2e7d4f"], unknown: ["Unclear", "#6b6058"] };

/** Crying patterns (14 days): findings, crying by hour of day with the fussy peak, and what the cries sound like. */
function cryPatterns(cp) {
  const W = 480, H = 130, bw = W / 24, max = Math.max(0.1, ...cp.by_hour.map((h) => h.avg_min));
  const peak = new Set([cp.peak.start, (cp.peak.start + 1) % 24]);
  const bars = cp.by_hour.map((h, i) => {
    const bh = Math.max(2, (H - 30) * h.avg_min / max);
    return `<rect x="${i * bw + 2}" y="${H - 16 - bh}" width="${bw - 4}" height="${bh}" rx="3" fill="${peak.has(i) ? "#f28c28" : "#f6c79a"}"><title>${i}:00 · ${h.avg_min} min</title></rect>`;
  }).join("");
  const ticks = [[0, "12 am"], [6, "6 am"], [12, "12 pm"], [18, "6 pm"]].map(([i, l]) => `<text x="${i * bw + 2}" y="${H - 2}">${l}</text>`).join("");
  const reasons = cp.reasons.slice().sort((a, b) => b.count - a.count).map((r) => {
    const [name, color] = REASON[r.label] || [r.label, "#6b6058"];
    return `<div class="row" style="gap:10px;align-items:center;margin:6px 0"><span style="width:120px">${name}</span>
      <span style="flex:1;height:12px;border-radius:6px;background:${color}22"><span style="display:block;height:12px;border-radius:6px;width:${Math.round(r.share * 100)}%;background:${color}"></span></span>
      <span class="small" style="width:70px">${Math.round(r.share * 100)}% · ${r.count}</span></div>`;
  }).join("");
  const ep = cp.episodes;
  return `<h2>Crying patterns (14 days)</h2>
    <div class="grid">
      <div class="card"><h3>What NOEMA noticed</h3>${cp.insights.length ? `<ul class="reasons">${cp.insights.map((x) => `<li>${esc(x)}</li>`).join("")}</ul>` : "<p>Not enough data yet.</p>"}
        <p class="small">${ep.count} cries · ${ep.per_day} a day · average ${ep.avg_min ?? "–"} min · longest ${ep.longest_min ?? "–"} min ·
          ${Math.round(cp.night_share * 100)}% at night${cp.this_week_avg_min != null ? ` · this week ${cp.this_week_avg_min} min/day (last week ${cp.last_week_avg_min ?? "–"})` : ""}</p></div>
      <div class="card"><h3>Crying by hour of day (average minutes)</h3>
        <svg viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="Crying by hour; peak ${cp.peak.start}:00 to ${cp.peak.end}:00">${bars}${ticks}</svg></div>
      <div class="card"><h3>What the cries sound like</h3>${reasons || "<p>No cry events.</p>"}
        <p class="small">From the room phone's on-device sound model; a hint, not a diagnosis.</p></div>
    </div>`;
}

function barChart(days, key, color, unit, floor = 0) {
  const vals = days.map((d) => d[key]);
  const present = vals.filter((v) => v !== null && v !== undefined && v !== 0);
  if (!present.length) return `<p class="small">No data in this period.</p>`;
  const max = Math.max(...present), min = floor;
  const W = 320, H = 120, bw = W / days.length;
  const bars = days.map((d, i) => {
    const v = d[key];
    if (v === null || v === undefined || v === 0) return "";
    const h = Math.max(2, (H - 32) * (v - min) / Math.max(0.1, max - min));
    return `<rect x="${i * bw + 1}" y="${H - 14 - h}" width="${Math.max(1, bw - 2)}" height="${h}" fill="${color}"><title>${d.date}: ${v} ${unit}</title></rect>`;
  }).join("");
  const label = `${days[0].date.slice(5)} … ${days[days.length - 1].date.slice(5)}`;
  const desc = days.filter((d) => d[key]).map((d) => `${d.date.slice(5)} ${d[key]}`).join(", ");
  return `<svg viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="${esc(desc)}">${bars}
    <text x="0" y="${H - 2}">${label}</text><text x="0" y="11">max ${max} ${unit}</text></svg>`;
}

// ---- medicines

async function tabMedicines(el, id) {
  const [meds, adh] = await Promise.all([api.get(`/v1/babies/${id}/medicines?include_stopped=true`), api.get(`/v1/babies/${id}/adherence?days=30`)]);
  const byName = Object.fromEntries(adh.medicines.map((a) => [a.name, a]));
  el.innerHTML = `
    <div class="row spread"><p class="muted">Changes reach the caregiver's phone within seconds.</p><button class="primary" id="add">Add medicine</button></div>
    <div class="grid">${meds.map((m) => {
      const a = byName[m.name];
      return `<div class="card">
        <div class="row spread"><h3>${esc(m.name)}</h3><span class="badge b-${m.status}">${m.status.replaceAll("_", " ")}</span></div>
        <div class="muted">${esc([m.ingredient, m.strength, m.form].filter(Boolean).join(" · "))}</div>
        <p><b>${esc(m.dose_text)}</b>${m.ends_on ? ` · until ${esc(m.ends_on)}` : ""}${m.instructions ? `<br>${esc(m.instructions)}` : ""}</p>
        ${m.source === "prescription_scan" ? `<p class="small">From a scanned prescription.</p>` : ""}
        ${m.approved_by ? `<p class="small">Approved by ${esc(m.approved_by)} (${esc(m.approved_by_role)})</p>` : ""}
        ${(m.unclear || []).map((u) => `<p class="unclear">⚠ Check ${esc(u.field.replaceAll("_", " "))}${u.note ? ": " + esc(u.note) : ""}</p>`).join("")}
        ${(m.check || []).map((c) => `<p class="check-${c.level}">${c.level === "ok" ? "✓" : c.level === "check" ? "!" : "i"} ${esc(c.message)}</p>`).join("")}
        ${a && a.planned ? `<p>Last 30 days: <b>${a.given} of ${a.planned}</b> doses given${a.refused ? `, ${a.refused} refused` : ""}${a.missed ? `, ${a.missed} missed` : ""}</p>` : ""}
        ${m.status === "stopped" ? "" : `<div class="row">
          ${m.status === "pending_review" ? `<button class="primary" data-approve="${m.id}">Approve</button>` : ""}
          <button data-edit="${m.id}">Edit</button>
          <button class="danger" data-stop="${m.id}">Stop</button></div>`}
      </div>`;
    }).join("") || "<p>No medicines.</p>"}</div>`;
  const reload = () => tabMedicines(el, id);
  el.querySelector("#add").onclick = () => medicineDialog(id, null, reload);
  el.querySelectorAll("[data-edit]").forEach((b) => (b.onclick = () => medicineDialog(id, meds.find((m) => m.id === b.dataset.edit), reload)));
  el.querySelectorAll("[data-approve]").forEach((b) => (b.onclick = async () => {
    try { await api.post(`/v1/babies/${id}/medicines/${b.dataset.approve}/approve`); toast("Approved. The caregiver's reminders start now."); reload(); }
    catch (e) { toast(e.message); }
  }));
  el.querySelectorAll("[data-stop]").forEach((b) => (b.onclick = async () => {
    if (!confirm("Stop this medicine? The caregiver will stop getting reminders.")) return;
    await api.post(`/v1/babies/${id}/medicines/${b.dataset.stop}/stop`); toast("Stopped."); reload();
  }));
}

function medicineDialog(babyId, m, onSaved) {
  const d = document.createElement("dialog");
  const first = m?.doses?.[0];
  const prn = !!m?.as_needed;
  d.innerHTML = `
    <form method="dialog" class="form">
      <h2 class="full" style="margin:0">${m ? "Edit " + esc(m.name) : "Add medicine"}</h2>
      <label class="full">Name <input name="name" required value="${esc(m?.name)}"></label>
      <label>Strength <input name="strength" placeholder="120 mg/5 ml" value="${esc(m?.strength)}"></label>
      <label>Form <select name="form">${["syrup", "drops", "tablet", "sachet", "other"].map((f) => `<option ${m?.form === f ? "selected" : ""}>${f}</option>`).join("")}</select></label>
      <label>Amount each time <input name="amount" type="number" step="0.1" min="0.1" required value="${esc(prn ? m.as_needed_amount : first?.amount ?? "")}"></label>
      <label>Unit <select name="unit">${["ml", "drops", "mg", "tablet", "sachet"].map((u) => `<option ${(prn ? m.as_needed_unit : first?.unit) === u ? "selected" : ""}>${u}</option>`).join("")}</select></label>
      <label class="full"><span><input type="checkbox" name="prn" ${prn ? "checked" : ""} style="min-height:auto"> Only when needed (SOS)</span></label>
      <label>Times (24 h, comma separated) <input name="times" placeholder="08:00, 14:00, 20:00" value="${esc((m?.doses || []).map((x) => x.time_of_day).join(", "))}"></label>
      <label>Days (empty = ongoing) <input name="days" type="number" min="1"></label>
      <label>Max per 24 h (SOS) <input name="max" type="number" min="1" value="${esc(m?.max_per_day ?? "")}"></label>
      <label>Hours between (SOS) <input name="gap" type="number" min="1" step="0.5" value="${esc(m?.min_hours_between ?? "")}"></label>
      <label class="full">Instructions <input name="instructions" value="${esc(m?.instructions)}"></label>
      <p class="full allergy" id="err" role="alert"></p>
      <div class="row full"><button class="primary" value="save">Save</button><button value="cancel" formnovalidate>Cancel</button></div>
    </form>`;
  document.body.appendChild(d);
  d.showModal();
  d.querySelector("form").addEventListener("submit", async (ev) => {
    if (ev.submitter?.value !== "save") return d.close();
    ev.preventDefault();
    const f = new FormData(ev.target);
    const isPrn = !!f.get("prn"), amount = parseFloat(f.get("amount")), unit = f.get("unit");
    const times = String(f.get("times")).split(/[,\s]+/).filter(Boolean).map((t) => t.padStart(5, "0"));
    if (!isPrn && (!times.length || times.some((t) => !/^\d{2}:\d{2}$/.test(t)))) return (d.querySelector("#err").textContent = "Give the times like 08:00, 20:00.");
    const body = { name: f.get("name"), strength: f.get("strength") || null, form: f.get("form"), instructions: f.get("instructions") || null,
      as_needed: isPrn, doses: isPrn ? [] : times.map((t) => ({ time_of_day: t, amount, unit })) };
    if (isPrn) Object.assign(body, { as_needed_amount: amount, as_needed_unit: unit, max_per_day: parseInt(f.get("max")) || null,
      min_hours_between: parseFloat(f.get("gap")) || null });
    if (parseInt(f.get("days"))) body.course_days = parseInt(f.get("days"));
    try {
      if (m) await api.put(`/v1/babies/${babyId}/medicines/${m.id}`, body); else await api.post(`/v1/babies/${babyId}/medicines`, body);
      d.close(); toast("Saved. The caregiver's phone updates now."); onSaved();
    } catch (e) { d.querySelector("#err").textContent = e.message; }
  });
  d.addEventListener("close", () => d.remove());
}

// ---- growth

async function tabGrowth(el, id) {
  const g = await api.get(`/v1/babies/${id}/growth`);
  const charts = ["weight", "length", "head"].map((k) => `<div class="card"><h3>${k[0].toUpperCase() + k.slice(1)} (${g.units[k]})</h3>${growthChart(g, k)}</div>`).join("");
  el.innerHTML = `<div class="grid">${charts}</div>
    <h2>Measurements</h2><div class="card"><table><tr><th>Date</th><th>Age (months)</th><th>Weight</th><th>Length</th><th>Head</th><th>Note</th></tr>
    ${g.points.slice().reverse().map((p) => `<tr><td>${p.date}</td><td>${p.age_months}</td>${["weight", "length", "head"].map((k) =>
      `<td>${p[k] ? `${p[k]} ${g.units[k]} <span class="small">(${p[k + "_percentile"]}th)</span>` : "-"}</td>`).join("")}<td>${esc(p.note || "")}</td></tr>`).join("")}
    </table><p class="small">${esc(g.source)}</p></div>`;
}

function growthChart(g, k) {
  const curves = g.curves[k], pts = g.points.filter((p) => p[k] && p.age_months <= 24);
  const maxM = Math.min(24, Math.max(12, ...pts.map((p) => p.age_months + 2)));
  const cs = curves.filter((c) => c.month <= maxM);
  const vals = cs.flatMap((c) => [c.p3, c.p97]).concat(pts.map((p) => p[k]));
  const lo = Math.min(...vals), hi = Math.max(...vals), W = 340, H = 220;
  const x = (m) => 24 + (W - 34) * m / maxM, y = (v) => H - 20 - (H - 30) * (v - lo) / (hi - lo);
  const line = (key, color, w) => `<polyline fill="none" stroke="${color}" stroke-width="${w}" points="${cs.map((c) => `${x(c.month)},${y(c[key])}`).join(" ")}"/>`;
  const desc = pts.map((p) => `${p.date}: ${p[k]} ${g.units[k]}, ${p[k + "_percentile"]}th centile`).join("; ");
  return `<svg viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="${esc(desc || "No measurements")}">
    ${line("p3", "#b3261e99", 1.5)}${line("p15", "#4a403866", 1)}${line("p50", "#1e6b34", 2.5)}${line("p85", "#4a403866", 1)}${line("p97", "#b3261e99", 1.5)}
    <polyline fill="none" stroke="#14110f" stroke-width="2" points="${pts.map((p) => `${x(p.age_months)},${y(p[k])}`).join(" ")}"/>
    ${pts.map((p) => `<circle cx="${x(p.age_months)}" cy="${y(p[k])}" r="4.5" fill="#f28c28" stroke="#14110f"><title>${p.date}: ${p[k]} (${p[k + "_percentile"]}th)</title></circle>`).join("")}
    <text x="24" y="${H - 4}">0</text><text x="${W - 40}" y="${H - 4}">${maxM} mo</text>
    <text x="0" y="12">${hi.toFixed(1)}</text><text x="0" y="${H - 22}">${lo.toFixed(1)}</text></svg>
    <p class="small">Green: 50th centile · grey: 15th/85th · red: 3rd/97th · orange: measurements</p>`;
}

// ---- vaccines and milestones

async function tabVaccines(el, id) {
  const v = await api.get(`/v1/babies/${id}/vaccines`);
  let last = "";
  el.innerHTML = `<div class="card"><table><tr><th>Visit</th><th>Due</th><th>Vaccine</th><th>Status</th></tr>${v.items.map((i) => {
    const head = i.visit !== last ? `<b>${esc(i.visit)}</b>` : ""; last = i.visit;
    return `<tr><td>${head}</td><td>${head ? esc(i.due) : ""}</td><td>${esc(i.name)}</td><td><span class="badge b-${i.status === "given" ? "given" : i.status === "overdue" ? "urgent" : i.status === "due" ? "watch" : "upcoming"}">${
      i.status}${i.given_on ? " " + esc(i.given_on) : ""}</span></td></tr>`;
  }).join("")}</table><p class="small">${esc(v.source)}</p></div>`;
}

async function tabMilestones(el, id) {
  const ms = await api.get(`/v1/babies/${id}/milestones`);
  el.innerHTML = `<p>Age: <b>${ms.age_months} months</b></p>
    ${ms.talk_to_doctor.length ? `<div class="card" style="border-left:6px solid var(--warn)"><b>Not seen yet:</b> ${esc(ms.talk_to_doctor.join("; "))}</div>` : ""}
    <div class="card" style="margin-top:12px"><table><tr><th>By</th><th>Milestone</th><th>Status</th></tr>${ms.items.map((i) =>
      `<tr><td>${i.band_months} mo</td><td>${esc(i.text)}</td><td><span class="badge b-${i.status === "done" ? "done" : i.status === "talk_to_doctor" ? "watch" : "upcoming"}">${
        i.status === "done" ? "seen " + esc(i.achieved_on) : i.status === "talk_to_doctor" ? "not yet (late)" : "not yet"}</span></td></tr>`).join("")}</table>
    <p class="small">${esc(ms.note)} ${esc(ms.source)}</p></div>`;
}

route();
