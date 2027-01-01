/* Drive Assist UI. Talks to the Android side through window.Android (see MainActivity.Bridge).
 * Also works in a desktop browser for looking at logs: open index.html and pick CSV files. */
(function () {
  "use strict";
  const N = window.Android || null;
  const A = window.DriveAnalysis;
  const $ = (s, el) => (el || document).querySelector(s);
  const $$ = (s, el) => Array.from((el || document).querySelectorAll(s));
  const esc = (s) => String(s == null ? "" : s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  const store = {
    get(k) { try { return JSON.parse(localStorage.getItem(k)); } catch (e) { return null; } },
    set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) { /* storage full or blocked */ } },
  };

  // ------------------------------------------------------------------ settings
  const DEFAULTS = { fuel: "E20", price: 103, currency: "₹", mass: 1350, autoStart: true, musicOnStart: false, keepScreen: true,
    speakSummary: true, slopeHint: true, home: "", work: "", dir: "", priceMode: "daily", priceCityFixed: "", priceCity: "", priceDate: "", priceHistory: "{}", priceStatus: "", priceStatusDate: "",
    carBt: "", carBtName: "", carAutoOpen: true, carOnDrive: true, carOrientation: "auto", carMaps: "panel", dnd: true, announce: true,
    autoReply: false, autoReplyText: "I'm driving right now, I'll reply when I stop." };
  const NATIVE_ONLY = ["dir", "priceCity", "priceDate", "priceHistory", "priceStatus", "priceStatusDate"];   // written by the app itself
  let S = Object.assign({}, DEFAULTS);
  try { S = Object.assign(S, N ? JSON.parse(N.getSettings()) : store.get("settings") || {}); } catch (e) { /* defaults */ }
  /** Save only the given keys, so values the app updated itself (like the fuel price) are never overwritten. */
  function saveSettings(...keys) {
    if (!N) { const out = Object.assign({}, S); NATIVE_ONLY.forEach((k) => delete out[k]); store.set("settings", out); return; }
    const out = {};
    keys.forEach((k) => { out[k] = S[k]; });
    N.setSettings(JSON.stringify(out));
  }
  function reloadSettings() {
    if (!N) return;
    try { Object.assign(S, JSON.parse(N.getSettings())); } catch (e) { /* keep */ }
  }
  /** The price on the day of the drive, from the daily price history; today's price if there is none. */
  function priceFor(name) {
    let h = {};
    try { h = JSON.parse(S.priceHistory || "{}"); } catch (e) { /* none */ }
    const t = nameTime(name);
    if (!t) return +S.price || 0;
    const d = new Date(t), p2 = (n) => String(n).padStart(2, "0");
    const key = `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}`;
    const days = Object.keys(h).filter((x) => x <= key).sort();
    return days.length ? +h[days[days.length - 1]] : +S.price || 0;
  }
  const opts = (name) => ({ fuel: S.fuel, price: priceFor(name), mass: +S.mass || 1350, name });
  const optKey = (name) => `${S.fuel}|${priceFor(name)}|${S.mass}`;

  // ------------------------------------------------------------------ formatting
  const f1 = (x) => (x == null || isNaN(x) ? "–" : (+x).toFixed(1));
  const f0 = (x) => (x == null || isNaN(x) ? "–" : Math.round(x).toString());
  const fKm = (km) => (km < 1 ? `${Math.round(km * 1000)} m` : `${km.toFixed(km < 10 ? 2 : 1)} km`);
  const fDur = (s) => A.fmtDur(s || 0);
  const fClock = (ms) => new Date(ms).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const fDay = (ms) => new Date(ms).toLocaleDateString([], { weekday: "short", day: "numeric", month: "short" });
  const fMoney = (x) => (S.price > 0 && x != null ? `${S.currency}${x < 10 ? x.toFixed(1) : Math.round(x)}` : "");
  // Money spent stays hidden until tapped; one tap shows every amount on screen for 10 seconds.
  let moneyUntil = 0, moneyTimer = null;
  const moneyShown = () => Date.now() < moneyUntil;
  const money = (x) => {
    const v = fMoney(x);
    if (!v) return "";
    return `<span class="money${moneyShown() ? " on" : ""}" data-v="${esc(v)}" role="button" aria-label="Tap to show the amount">${moneyShown() ? esc(v) : esc(S.currency) + " ···"}</span>`;
  };
  function showMoney(on) {
    moneyUntil = on ? Date.now() + 10000 : 0;
    $$(".money").forEach((el) => { el.classList.toggle("on", on); el.textContent = on ? el.dataset.v : `${S.currency} ···`; });
    clearTimeout(moneyTimer);
    if (on) moneyTimer = setTimeout(() => showMoney(false), 10000);
  }
  // pointerdown, because the live numbers are redrawn every second; the click is swallowed so cards don't open
  document.addEventListener("pointerdown", (e) => { if (e.target.closest && e.target.closest(".money")) showMoney(!moneyShown()); }, true);
  document.addEventListener("click", (e) => { if (e.target.closest && e.target.closest(".money")) { e.stopPropagation(); e.preventDefault(); } }, true);
  const fMl = (ml) => (ml >= 1000 ? `${(ml / 1000).toFixed(2)} L` : `${Math.round(ml)} mL`);
  const ratingOf = (score) => (score == null ? "none" : score >= 75 ? "good" : score >= 55 ? "fair" : "poor");
  const RATING_TEXT = { good: "Efficient", fair: "Average", poor: "Inefficient" };
  function nameTime(name) {
    const m = /(\d{4})(\d\d)(\d\d)-(\d\d)(\d\d)(\d\d)/.exec(name || "");
    return m ? new Date(+m[1], m[2] - 1, +m[3], +m[4], +m[5], +m[6]).getTime() : null;
  }

  let toastTimer;
  function toast(msg) {
    const t = $("#toast"); t.textContent = msg; t.classList.add("on");
    clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.remove("on"), 3200);
  }

  // ------------------------------------------------------------------ navigation
  let view = "drive", reportOpen = false;
  function show(v) {
    view = v;
    $$(".view:not(.full)").forEach((el) => el.classList.toggle("hidden", el.id !== "v-" + v));
    $$("#tabs button").forEach((b) => b.classList.toggle("on", b.dataset.v === v));
    if (v === "trips") renderTrips();
    if (v === "settings") renderSettings();
    if (v === "drive" && liveMap) setTimeout(() => liveMap.invalidateSize(), 50);
  }
  $$("#tabs button").forEach((b) => b.addEventListener("click", () => { if (reportOpen) closeReport(); show(b.dataset.v); }));

  // ------------------------------------------------------------------ live drive
  let lastIdleHtml = "", st = { state: "idle" }, liveMap = null, livePath = null, liveDot = null, trackLen = 0, lastState = "", startClicked = 0;
  const ICON_SVG = {
    good: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M5 12l5 5 9-10"/></svg>',
    warn: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M12 8v5M12 17h0"/><circle cx="12" cy="12" r="9"/></svg>',
  };

  function coach(s) {
    const v = s.v || {}, spd = v.SPEED || 0;
    if (v.ECT != null && v.ECT < 60 && spd > 3) return ["info", "Engine still warming up: drive gently for the first few minutes."];
    if (s.climb) return ["warn", "Climbing in a high gear: move the lever to S (or press firmly once so it shifts down). Back to D at the top."];
    if (s.pedal != null && s.pedal > 55 && spd > 2) return ["bad", "Easy on the pedal: hard acceleration costs the most fuel."];
    if (v.RPM > 3000) return ["warn", "High revs. Ease off so the gearbox shifts up."];
    if (spd > 92) return ["warn", "Above 90 km/h, air drag rises steeply. 80–90 is the sweet spot."];
    if (s.idleNow > 60) return ["warn", `Stopped for ${fDur(s.idleNow)}. If the wait will be longer, switch off.`];
    if (s.coasting) return ["good", "Coasting: the engine is using no fuel right now."];
    if (s.ikmpl != null && spd > 20) {
      const ref = A.refKmpl(spd, A.FUELS[S.fuel]);
      if (s.ikmpl >= ref) return ["good", `Efficient: ${f1(s.ikmpl)} km/L at this speed.`];
      if (s.ikmpl < 0.5 * ref) return ["warn", "Lots of fuel for this speed. Hold the pedal steady."];
    }
    return null;
  }

  // End trip: the first tap arms the button for 3 s, the second ends and saves the drive
  function endButton(b) {
    if (!b) return;
    let armed = 0;
    b.onclick = () => {
      if (!N) return;
      if (Date.now() < armed) { N.stopDrive(); b.disabled = true; b.textContent = "Saving…"; return; }
      armed = Date.now() + 3000;
      b.textContent = "Tap again to end";
      setTimeout(() => { if (!b.disabled) b.textContent = "End trip"; }, 3000);
    };
  }

  function renderLive() {
    const el = $("#live");
    const s = st;
    $("#chip-adapter").innerHTML = `<i class="dot ${s.state === "recording" ? "ok" : s.state === "error" ? "bad" : s.state === "connecting" || s.state === "reconnecting" ? "warn" : ""}"></i><span>${s.state === "recording" ? esc((s.volts || "").replace(/\s+/g, "") || "Adapter") : "Adapter"}</span>`;
    const g = s.gps;
    $("#chip-gps").innerHTML = `<i class="dot ${g ? (g.age < 5 && g.acc < 25 ? "ok" : "warn") : ""}"></i><span>${g ? "±" + f0(g.acc) + " m" : "GPS"}</span>`;

    if (isRec(s.state)) {
      if (!isRec(lastState)) {
        el.innerHTML = `
          <div class="card">
            <div class="row between" style="margin-bottom:10px"><span class="chip"><i class="dot rec"></i><b id="l-time" class="num">0:00</b></span><span class="small muted num grow" style="text-align:right;margin-right:10px" id="l-rate"></span><button class="btn danger small-btn" id="l-end">End trip</button></div>
            <div class="hero">
              <div><div class="label" id="l-slabel">Speed</div><div class="big num" id="l-speed">0<small>km/h</small></div></div>
              <div><div class="label" id="l-ilabel">Right now</div><div class="mid num" id="l-inst">–</div><div class="meter"><i id="l-meter" style="width:0"></i></div></div>
            </div>
            <div id="l-coach"></div>
          </div>
          <div class="card">
            <div class="grid two" style="margin-bottom:8px">
              <div class="stat"><span>Distance</span><b id="l-km">0 m</b></div>
              <div class="stat"><span>Trip average</span><b id="l-kmpl">–</b></div>
              <div class="stat"><span>Fuel used</span><b id="l-fuel">0 mL</b></div>
              <div class="stat"><span>Cost</span><b id="l-cost">–</b></div>
            </div>
            <div class="grid">
              <div class="stat"><span>RPM</span><b id="l-rpm">–</b></div>
              <div class="stat"><span>Coolant</span><b id="l-ect">–</b></div>
              <div class="stat"><span>Pedal</span><b id="l-pedal">–</b></div>
              <div class="stat"><span>Fuel rate</span><b id="l-lph">–</b></div>
              <div class="stat"><span>Coasted</span><b id="l-coast">–</b></div>
              <div class="stat"><span>Idle</span><b id="l-idle">–</b></div>
            </div>
            <div class="map" id="l-map"></div>
          </div>
          <button class="btn danger block" id="l-stop" style="margin-bottom:12px">Stop and save drive</button>`;
        $("#l-stop").onclick = () => { N && N.stopDrive(); $("#l-stop").disabled = true; $("#l-stop").textContent = "Saving…"; };
        endButton($("#l-end"));
        initLiveMap();
        if (N && S.keepScreen) N.keepScreenOn(true);
        if (N && S.carOnDrive && lastState) enterCar();
      }
      const v = s.v || {};
      const m = Math.floor(s.elapsed / 60), sec = Math.floor(s.elapsed % 60);
      $("#l-time").textContent = m >= 60 ? `${Math.floor(m / 60)}:${String(m % 60).padStart(2, "0")}:${String(sec).padStart(2, "0")}` : `${m}:${String(sec).padStart(2, "0")}`;
      $("#l-rate").textContent = `${f1(s.rate)} readings/s`;
      $("#l-speed").innerHTML = `${f0(v.SPEED || 0)}<small>km/h</small>`;
      $("#l-slabel").textContent = s.gear ? `Speed · gear ${s.gear}` : "Speed";
      const spd = v.SPEED || 0;
      if (spd > 3 && s.ikmpl != null) {
        $("#l-ilabel").textContent = "Right now";
        $("#l-inst").innerHTML = `${s.ikmpl >= 99 ? "99+" : f1(s.ikmpl)}<small>km/L</small>`;
        const ref = A.refKmpl(spd, A.FUELS[S.fuel]), r = s.ikmpl / ref;
        $("#l-meter").style.width = Math.min(100, r * 70) + "%";
        $("#l-meter").style.background = r >= 0.95 ? "var(--good)" : r >= 0.7 ? "var(--fair)" : "var(--poor)";
      } else {
        $("#l-ilabel").textContent = "Standing";
        $("#l-inst").innerHTML = `${s.lph != null ? f1(s.lph) : "–"}<small>L/h</small>`;
        $("#l-meter").style.width = "0";
      }
      const c = s.state === "reconnecting" ? ["bad", s.msg] : coach(s);
      $("#l-coach").innerHTML = c ? `<div class="coach ${c[0]}">${c[0] === "good" ? ICON_SVG.good : ICON_SVG.warn}<span>${esc(c[1])}</span></div>` : "";
      $("#l-km").textContent = fKm(s.km || 0);
      $("#l-kmpl").textContent = s.kmpl ? `${f1(s.kmpl)} km/L` : "–";
      $("#l-fuel").textContent = fMl((s.fuelL || 0) * 1000);
      $("#l-cost").innerHTML = money((s.fuelL || 0) * S.price) || "–";
      $("#l-rpm").textContent = f0(v.RPM);
      $("#l-ect").textContent = v.ECT != null ? `${f0(v.ECT)} °C` : "–";
      $("#l-pedal").textContent = s.pedal != null ? `${f0(s.pedal)}%` : "–";
      $("#l-lph").textContent = s.lph != null ? `${f1(s.lph)} L/h` : "–";
      $("#l-coast").textContent = fKm(s.coastKm || 0);
      const it = Math.round(s.idleTotal || 0);
      $("#l-idle").textContent = it < 60 ? `${it} s` : `${Math.floor(it / 60)}:${String(it % 60).padStart(2, "0")}`;
      updateLiveMap(s);
    } else {
      if (isRec(lastState)) {
        if (N) N.keepScreenOn(false);
        if (liveMap) { liveMap.remove(); liveMap = null; }
        trackLen = 0;
        if (carOn) exitCar(true);
        if (s.lastDrive) setTimeout(() => openReport(s.lastDrive, S.speakSummary), 600);
      }
      const busy = s.state === "connecting" || s.state === "stopping" || Date.now() - startClicked < 2500 && s.state !== "error";
      const last = s.lastDrive || (store.get("lastDrive") || null);
      const sum = last ? summaryFor(last) : null;
      const html = `
        <div class="card">
          ${busy ? `<div class="start-wrap"><div class="spinner"></div><div class="muted" style="margin-top:6px">${esc(s.msg || "Starting…")}</div></div>` : `
          <div class="start-wrap"><button class="start-btn" id="start"><span>Start drive<small>OBD + GPS</small></span></button></div>
          ${s.state === "error" ? `<div class="coach bad">${ICON_SVG.warn}<span>${esc(s.msg)}</span></div>` :
            s.msg ? `<div class="coach info"><span>${esc(s.msg)}</span></div>` :
            `<p class="small muted" style="text-align:center;margin:0">${S.autoStart ? "Plug in the vLinker and recording starts by itself, or tap Start." : "Plug in the vLinker, then tap Start."} It keeps recording with the screen off.</p>`}`}
        </div>
        ${last ? `<div class="card trip" id="last-drive" role="button">
            <div class="score ${ratingOf(sum && sum.score)}">${sum ? sum.score : "…"}</div>
            <div class="grow"><div class="when">Last drive · ${esc(fDay(nameTime(last) || Date.now()))}, ${esc(fClock(nameTime(last) || Date.now()))}</div>
            <div class="small muted">${sum ? `${fKm(sum.km)} · ${fDur(sum.durS)} · ${sum.kmpl ? f1(sum.kmpl) + " km/L" : "–"}` : "Tap for the analysis"}</div></div>
            <span class="muted">›</span></div>` : ""}`;
      if (html === lastIdleHtml && lastState === s.state) return;
      lastIdleHtml = html;
      el.innerHTML = html;
      const sb = $("#start");
      if (sb) sb.onclick = () => {
        if (!N) { toast("Recording needs the Android app."); return; }
        startClicked = Date.now(); N.startDrive(); lastIdleHtml = ""; renderLive();
      };
      const ld = $("#last-drive");
      if (ld) ld.onclick = () => openReport(last);
    }
    lastState = s.state;
  }

  function tiles(map) {
    map.attributionControl.setPrefix('<a href="https://leafletjs.com">Leaflet</a>');
    return L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png",
      { maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>' });
  }

  function initLiveMap() {
    if (!window.L) return;
    liveMap = L.map("l-map", { zoomControl: false, attributionControl: true }).setView([20.6, 78.9], 4);
    tiles(liveMap).addTo(liveMap);
    livePath = L.polyline([], { color: css("--accent"), weight: 5, opacity: .9 }).addTo(liveMap);
    liveDot = L.circleMarker([0, 0], { radius: 7, color: "#fff", weight: 2, fillColor: css("--accent"), fillOpacity: 1 });
    trackLen = 0;
  }

  function updateLiveMap(s) {
    if (!liveMap || !N) return;
    if (s.trackLen > trackLen) {
      const pts = JSON.parse(N.track(trackLen));
      trackLen += pts.length;
      pts.forEach((p) => livePath.addLatLng([p[0], p[1]]));
    }
    if (s.gps) {
      const ll = [s.gps.lat, s.gps.lon];
      if (!liveMap.hasLayer(liveDot)) { liveDot.addTo(liveMap); liveMap.setView(ll, 16); }
      liveDot.setLatLng(ll);
      if (!liveMap.getBounds().pad(-0.2).contains(ll)) liveMap.panTo(ll);
    }
  }

  const isRec = (state) => state === "recording" || state === "reconnecting";
  const fElapsed = (sec) => {
    const m = Math.floor(sec / 60), s2 = Math.floor(sec % 60);
    return m >= 60 ? `${Math.floor(m / 60)}:${String(m % 60).padStart(2, "0")}:${String(s2).padStart(2, "0")}` : `${m}:${String(s2).padStart(2, "0")}`;
  };
  function poll() {
    if (N) {
      try { st = JSON.parse(N.status()); } catch (e) { /* keep last */ }
      if (st.lastDrive) store.set("lastDrive", st.lastDrive);
    }
    renderLive();
    carRender();
    pollCall();
    pollInbox();
  }
  setInterval(poll, 1000);

  // ------------------------------------------------------------------ now playing (YouTube Music or whatever plays)
  let np = { access: false }, npAt = 0, npArtId = "", npHold = 0, seeking = false;
  const ICON_PLAY = '<path d="M8 5v14l11-7z"/>', ICON_PAUSE = '<path d="M6 5h4v14H6zM14 5h4v14h-4z"/>';
  const mmss = (ms) => { const t = Math.max(0, Math.round(ms / 1000)); return `${Math.floor(t / 60)}:${String(t % 60).padStart(2, "0")}`; };
  function pollMedia() {
    if (!N || !N.nowPlaying) return;
    try { np = JSON.parse(N.nowPlaying()); npAt = Date.now(); } catch (e) { return; }
    if (np.artId && np.artId !== npArtId) {
      npArtId = np.artId;
      const art = N.nowPlayingArt();
      ["#np-art", "#c-art"].forEach((id) => {
        const el = $(id);
        el.style.backgroundImage = art ? `url("${art}")` : "";
        el.classList.toggle("has-art", !!art);
      });
    }
    renderMedia();
  }
  function renderMedia() {
    $("#np-access").classList.toggle("hidden", !N || !!np.access);
    const has = !!np.title;
    $("#np-title").textContent = has ? np.title : "YouTube Music";
    $("#np-artist").textContent = has ? [np.artist, np.album].filter(Boolean).join(" · ") : np.access ? "Nothing playing. Tap play to resume, or say \"play …\"" : "Tap play to resume the last song";
    $("#c-title").textContent = has ? np.title : "YouTube Music";
    $("#c-artist").textContent = has ? [np.artist, np.album].filter(Boolean).join(" · ") : "Tap play to resume, or say \"play …\"";
    if (!has && npArtId) { npArtId = ""; ["#np-art", "#c-art"].forEach((id) => { $(id).style.backgroundImage = ""; $(id).classList.remove("has-art"); }); }
    if (Date.now() > npHold) setPlayIcon(np.playing);
    const dur = np.dur > 0 ? np.dur : 0;
    $("#np-bar").classList.toggle("hidden", !(has && dur));
    $("#c-bar").classList.toggle("hidden", !(has && dur));
    if (has && dur && !seeking) {
      const pos = Math.min(dur, (np.pos || 0) + (np.playing ? (Date.now() - npAt) * (np.speed || 1) : 0));
      $("#np-fill").style.width = $("#c-fill").style.width = (pos / dur * 100) + "%";
      $("#np-pos").textContent = mmss(pos);
      $("#np-dur").textContent = mmss(dur);
    }
  }
  function setPlayIcon(playing) { $("#np-icon").innerHTML = $("#c-icon").innerHTML = playing ? ICON_PAUSE : ICON_PLAY; }
  $("#music-open").onclick = () => (N ? N.openMusic() : window.open("https://music.youtube.com"));
  $("#np-allow").onclick = () => N && N.openNotificationAccess();
  $$("[data-media]").forEach((b) => b.addEventListener("click", () => {
    if (!N) return;
    const a = b.dataset.media;
    if (a === "toggle") {           // show the new state at once; the session confirms it a moment later
      np.playing = !np.playing; npHold = Date.now() + 1200;
      setPlayIcon(np.playing);
    }
    N.media(a);
    setTimeout(pollMedia, 350); setTimeout(pollMedia, 1100);
    if (carOn && N.pipRefresh) setTimeout(() => N.pipRefresh(), 900);
  }));
  function seekBar(track) {
    if (!track) return;
    let drag = false;
    const frac = (e) => { const r = track.getBoundingClientRect(); return Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); };
    const show = (f) => { $("#np-fill").style.width = $("#c-fill").style.width = f * 100 + "%"; $("#np-pos").textContent = mmss(f * np.dur); };
    track.addEventListener("pointerdown", (e) => {
      if (!N || !np.dur) return;
      drag = seeking = true;
      try { track.setPointerCapture(e.pointerId); } catch (_) { }
      show(frac(e));
      e.preventDefault();
    });
    track.addEventListener("pointermove", (e) => { if (drag) show(frac(e)); });
    track.addEventListener("pointerup", (e) => {
      if (!drag) return;
      drag = seeking = false;
      const ms = frac(e) * np.dur;
      np.pos = ms; npAt = Date.now();
      N.seek(ms);
      setTimeout(pollMedia, 400);
    });
    track.addEventListener("pointercancel", () => { drag = seeking = false; });
  }
  seekBar($("#np-track"));
  seekBar($("#c-bar .track"));
  setInterval(() => { if (carOn || (view === "drive" && !reportOpen && !document.hidden)) { pollMedia(); pollNav(); } else renderMedia(); }, 1000);

  // ------------------------------------------------------------------ Google Maps
  let navLive = false, nav = {};
  function pollNav() {
    if (!N || !N.navInfo) return;
    let n;
    try { n = JSON.parse(N.navInfo()); } catch (e) { return; }
    nav = n;
    navLive = !!n.active;
    $("#nav-live").classList.toggle("hidden", !navLive);
    $("#nav-idle").classList.toggle("hidden", navLive);
    if (navLive) { $("#nav-title").textContent = n.title; $("#nav-text").textContent = n.text || ""; $("#nav-sub").textContent = n.sub || ""; }
  }
  function renderNavChips() {
    const chips = [];
    if (S.home) chips.push(["Home", () => N.navigate(S.home)]);
    if (S.work) chips.push(["Work", () => N.navigate(S.work)]);
    chips.push(["Petrol pump", () => N.mapsSearch("petrol pump")], ["Parking", () => N.mapsSearch("parking")],
      ["CNG", () => N.mapsSearch("CNG station")], ["Open Maps", () => N.openMaps()]);
    if (!S.home) chips.splice(chips.length - 1, 0, ["Set home…", () => show("settings")]);
    ["#nav-chips", "#cn-chips"].forEach((sel) => {
      const el = $(sel), list = sel === "#cn-chips" ? chips.filter((c) => c[0] !== "Open Maps" && c[0] !== "Set home…") : chips;
      el.innerHTML = list.map((c, i) => `<button type="button" data-i="${i}">${esc(c[0])}</button>`).join("");
      $$("button", el).forEach((b) => b.addEventListener("click", () => { const c = list[+b.dataset.i]; if (!N && c[0] !== "Set home…") return toast("Needs the Android app."); c[1](); }));
    });
  }
  $("#nav-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const d = $("#nav-dest").value.trim();
    if (!d) return;
    if (!N) return toast("Needs the Android app.");
    N.navigate(resolvePlace(d));
    $("#nav-dest").blur();
  });
  $("#nav-open").onclick = () => N && N.openMaps();
  function resolvePlace(p) {
    const l = p.toLowerCase().replace(/[.!?]$/, "").trim();
    if (/^(my )?(home|house)$/.test(l) && S.home) return S.home;
    if (/^(my )?(work|office)$/.test(l) && S.work) return S.work;
    return p;
  }

  // ------------------------------------------------------------------ voice
  function tripSentence() {
    const s = st;
    if (s.state === "recording") {
      const m = Math.round(s.elapsed / 60);
      return `So far ${spokenKm(s.km)} in ${m} minute${m === 1 ? "" : "s"}` +
        (s.kmpl ? `, at ${(+s.kmpl).toFixed(1)} kilometres per litre` : "") +
        `. Fuel used ${Math.round((s.fuelL || 0) * 1000)} millilitres.`;
    }
    const last = store.get("lastDrive"), sum = last && summaryFor(last);
    return sum ? `Your last drive was ${spokenKm(sum.km)} at ${sum.kmpl ? sum.kmpl.toFixed(1) : "unknown"} kilometres per litre, score ${sum.score}.` : "No drive is being recorded.";
  }
  const spokenKm = (km) => (km < 1 ? `${Math.round((km || 0) * 1000)} metres` : `${km.toFixed(1)} kilometres`);
  function handleVoice(raw) {
    const t = raw.trim().replace(/[.!?]+$/, ""), l = t.toLowerCase();
    let m, did;
    if (/^(answer|pick up|accept)( the)?( call| it| phone)?$/.test(l)) { N.answerCall(); did = "Answering"; }
    else if (/^(decline|reject|hang up|end( the)? call|cut( the)? call|disconnect)$/.test(l)) { N.endCall(); did = "Ending the call"; }
    else if ((m = t.match(/^(?:call|phone|ring|dial)\s+(.+)$/i))) { callByName(m[1]); did = `Calling ${m[1]}`; }
    else if (/\b(read|any|check)\b.*\b(message|messages|texts?|whatsapps?|chats?)\b/.test(l)) { readMessages(); did = "Reading messages"; }
    else if ((m = t.match(/^(?:reply|respond|text back|message back)(?:\s+to\s+(.+?))?(?:\s+(?:saying|that|with)\s+(.+))?$/i))) { replyByVoice(m[1], m[2]); did = "Reply"; }
    else if (/^(open |start |enter )?car mode$/.test(l)) { enterCar(); did = "Car mode"; }
    else if (/^(exit|close|leave|stop) car mode$/.test(l)) { exitCar(); did = "Closed car mode"; }
    else if (/\b(start|begin)\b.*\b(drive|recording|logging|trip)\b/.test(l)) { N.startDrive(); startClicked = Date.now(); did = "Starting the drive"; }
    else if (/\b(stop|end|finish|save)\b.*\b(drive|recording|logging|trip)\b/.test(l)) { N.stopDrive(); did = "Stopping and saving the drive"; }
    else if (/^(pause|stop)( the)?( music| song| playback)?$/.test(l)) { N.media("pause"); did = "Paused"; }
    else if (/^(resume|play|continue|unpause)( the)?( music| song)?$/.test(l)) { N.media("play"); did = "Playing"; }
    else if (/^(next|skip)( song| track)?$/.test(l)) { N.media("next"); did = "Next song"; }
    else if (/^(previous|go back|last)( song| track)?$/.test(l)) { N.media("prev"); did = "Previous song"; }
    else if ((m = t.match(/^(?:play|put on|listen to)\s+(.+?)(?:\s+on youtube music)?$/i))) { N.playMusic(m[1]); did = `Playing "${m[1]}" on YouTube Music`; }
    else if ((m = t.match(/^(?:navigate|directions|take me|drive|route|go)\s+(?:me\s+)?(?:to\s+)?(.+)$/i))) { const d = resolvePlace(m[1]); N.navigate(d); did = `Navigating to ${d}`; }
    else if (/\b(petrol|fuel|gas|diesel)\b.*\b(pump|station|bunk)\b|\b(pump|station|bunk)\b.*\b(near|nearby)\b/.test(l)) { N.mapsSearch("petrol pump"); did = "Petrol pumps nearby"; }
    else if (/\bparking\b/.test(l)) { N.mapsSearch("parking"); did = "Parking nearby"; }
    else if (/^(open )?(google )?maps$/.test(l)) { N.openMaps(); did = "Opening Google Maps"; }
    else if (/how am i doing|how('s| is) (my|the) (drive|trip|mileage)|\b(mileage|fuel economy|efficiency|km per litre|kilometres per litre|fuel used)\b/.test(l)) {
      const say = tripSentence(); N.speak(say); did = say;
    } else { N.askGemini(t); did = "Asking Gemini"; }
    $("#voice-sub").innerHTML = `<b style="color:var(--text)">"${esc(t)}"</b> · ${esc(did)}`;
    if (carOn) toast(`"${t}" · ${did}`);
  }
  $("#voice-btn").onclick = () => (N ? N.voice("", "") : toast("Voice needs the Android app."));
  $("#gemini-btn").onclick = () => (N ? N.assistant() : window.open("https://gemini.google.com"));

  // ------------------------------------------------------------------ trips
  const memFiles = {};   // browser mode: name -> text
  function listDrives() {
    if (N) { try { return JSON.parse(N.listDrives()); } catch (e) { return []; } }
    return Object.keys(memFiles).sort().reverse().map((name) => ({ name, size: memFiles[name].length, mtime: nameTime(name) || 0 }));
  }
  async function loadText(name) {
    if (!N) return memFiles[name];
    const r = await fetch("/drives/" + encodeURIComponent(name), { cache: "no-store" });
    if (!r.ok) throw new Error("Could not read " + name);
    return r.text();
  }
  const sumKey = (d) => `sum4:${d.name}:${d.size}:${optKey(d.name)}`;
  function summaryFor(name) {
    const d = listDrives().find((x) => x.name === name);
    return d ? store.get(sumKey(d)) : null;
  }
  function makeSummary(r) {
    return { km: r.km, durS: r.durS, kmpl: r.kmpl, score: r.score, fuelL: r.fuelL, cost: r.cost, start: r.start, gps: r.hasGps };
  }

  let summarizing = false;
  async function summarizeMissing(list) {
    if (summarizing) return;
    summarizing = true;
    try {
      for (const d of list) {
        if (!/^obd-|^imported/i.test(d.name) || store.get(sumKey(d))) continue;
        try {
          const r = A.analyze(await loadText(d.name), opts(d.name));
          store.set(sumKey(d), makeSummary(r));
        } catch (e) {
          store.set(sumKey(d), { error: String(e.message || e) });
        }
        if (view === "trips" && !reportOpen) renderTrips(true);
        await new Promise((res) => setTimeout(res, 30));
      }
    } finally { summarizing = false; }
  }

  function renderTrips(fromSummarizer) {
    const list = listDrives().filter((d) => /\.csv$/i.test(d.name) && !/^scan-/i.test(d.name));
    const el = $("#trip-list");
    $("#file-pick").classList.toggle("hidden", !!N);
    if (!list.length) {
      el.innerHTML = `<div class="card empty">No drives yet.<br>Tap <b>Start drive</b> on the Drive tab${N ? ", or import older logs with the button above" : ""}.</div>`;
      $("#totals").innerHTML = "";
      return;
    }
    let tk = 0, tl = 0, tc = 0, nd = 0;
    el.innerHTML = list.map((d) => {
      const s = store.get(sumKey(d));
      const when = (s && s.start) || nameTime(d.name) || d.mtime;
      if (s && !s.error) { tk += s.km; tl += s.fuelL; tc += s.cost || 0; nd++; }
      const sub = !s ? "Analysing…" : s.error ? esc(s.error) : `${fKm(s.km)} · ${fDur(s.durS)} · ${s.kmpl ? f1(s.kmpl) + " km/L" : "–"}${s.cost ? " · " + money(s.cost) : ""}${s.gps ? "" : " · no GPS"}`;
      return `<div class="card trip" data-name="${esc(d.name)}" role="button">
        <div class="score ${s && !s.error ? ratingOf(s.score) : "none"}">${s && !s.error ? s.score : s ? "!" : "…"}</div>
        <div class="grow"><div class="when">${esc(fDay(when))}, ${esc(fClock(when))}</div><div class="small muted">${sub}</div></div>
        <span class="muted">›</span></div>`;
    }).join("");
    $$(".trip[data-name]", el).forEach((c) => c.addEventListener("click", () => openReport(c.dataset.name)));
    $("#totals").innerHTML = nd ? `<div class="card"><div class="grid">
        <div class="stat"><span>${nd} drive${nd > 1 ? "s" : ""}</span><b>${fKm(tk)}</b></div>
        <div class="stat"><span>Fuel</span><b>${f1(tl)} L</b></div>
        <div class="stat"><span>Average</span><b>${tl > 0 ? f1(tk / tl) : "–"} km/L</b></div></div>
        ${tc > 0 ? `<div class="small muted" style="margin-top:8px">Fuel cost about ${money(tc)} in total.</div>` : ""}</div>` : "";
    if (!fromSummarizer) summarizeMissing(list);
  }

  $("#import-btn").onclick = () => (N ? N.importDrives() : $("#file-pick input").click());
  $("#s-import").onclick = () => N && N.importDrives();
  $("#file-pick input").addEventListener("change", async (e) => {
    for (const f of e.target.files) memFiles[f.name] = await f.text();
    renderTrips();
  });

  // ------------------------------------------------------------------ report
  let rep = null, repName = null, repMap = null, repLayers = [], chartMetric = "v";
  async function openReport(name, speakIt) {
    repName = name;
    reportOpen = true;
    $("#v-report").classList.remove("hidden");
    $("#v-report").scrollTop = 0;
    const when = nameTime(name);
    $("#report-title").textContent = when ? `${fDay(when)}, ${fClock(when)}` : name;
    $("#report").innerHTML = `<div class="card"><div class="spinner"></div><p class="muted" style="text-align:center">Analysing the drive…</p></div>`;
    try {
      const text = await loadText(name);
      await new Promise((r) => setTimeout(r, 20));
      rep = A.analyze(text, opts(name));
      const d = listDrives().find((x) => x.name === name);
      if (d) store.set(sumKey(d), makeSummary(rep));
      if (repName === name) renderReport(rep);
      if (speakIt && N && rep.km > 0.1) {
        const top = rep.tips.find((x) => x.wasteMl >= 5);
        N.speak(`Drive saved. ${spokenKm(rep.km)} at ${rep.kmpl ? rep.kmpl.toFixed(1) : "unknown"} kilometres per litre. Score ${rep.score}.` +
          (top ? ` Biggest saving: ${top.title.toLowerCase()}.` : " Smooth drive."));
      }
    } catch (e) {
      $("#report").innerHTML = `<div class="card"><h2>Couldn't analyse this file</h2><p class="muted">${esc(e.message || e)}</p></div>`;
    }
  }
  function closeReport() {
    reportOpen = false;
    $("#v-report").classList.add("hidden");
    if (repMap) { repMap.remove(); repMap = null; }
    rep = null;
    if (view === "trips") renderTrips(true);
    if (view === "drive") { lastIdleHtml = ""; renderLive(); }
  }
  $("#report-back").onclick = closeReport;
  $("#report-del").onclick = () => {
    if (!repName || !confirm("Delete this drive? The CSV file is removed from the phone.")) return;
    if (N) N.deleteDrive(repName); else delete memFiles[repName];
    if (store.get("lastDrive") === repName) store.set("lastDrive", null);
    toast("Drive deleted");
    closeReport();
    renderTrips();
  };

  const EVENT_INFO = {
    hardAccel: ["Hard acceleration", "--fair"], hardBrake: ["Hard braking", "--poor"], longIdle: ["Long idle", "--accent"],
    highRpm: ["High revs", "--fair"], overspeed: ["Fast cruising", "--poor"], climb: ["Climb in a high gear", "--fair"],
  };
  function eventText(e) {
    switch (e.type) {
      case "hardAccel": return `${Math.round(e.v0)}→${Math.round(e.v1)} km/h` + (e.amax > 0 ? `, ${(e.amax / 9.81).toFixed(2)} g` : "") + (e.pmax ? `, pedal ${Math.round(e.pmax)}%` : "");
      case "hardBrake": return `${Math.round(e.v0)}→${Math.round(e.v1)} km/h, ${(-e.amin / 9.81).toFixed(2)} g`;
      case "longIdle": return `${fDur(e.dur)} standing, ${fMl(e.fuelG / A.FUELS[S.fuel].density * 1000)}`;
      case "highRpm": return `up to ${Math.round(e.rmax)} rpm for ${fDur(e.dur)}`;
      case "overspeed": return `up to ${Math.round(e.vmax)} km/h for ${fDur(e.dur)}`;
      case "climb": return `${fDur(e.dur)} at ${Math.round(e.vavg)} km/h, ${Math.round(e.ravg)} rpm` + (e.grade > 0 ? `, about ${Math.round(e.grade * 100)}% slope` : "");
      default: return "";
    }
  }

  function renderReport(r) {
    const when = r.start || nameTime(r.name);
    const clock = (t) => (when ? fClock(when + t * 1000) : `${Math.round(t / 60)} min`);
    const rating = ratingOf(r.score);
    const dens = A.FUELS[S.fuel].density;
    const ml = (g) => (g / dens) * 1000;
    const circ = 2 * Math.PI * 42;
    const bad = r.stretches.filter((s) => s.rating !== "good" && s.extraG / dens * 1000 >= 3).sort((a, b) => b.extraG - a.extraG);
    const best = r.stretches.filter((s) => s.rating === "good" && s.km >= 0.2).sort((a, b) => b.ratio * Math.sqrt(b.km) - a.ratio * Math.sqrt(a.km)).slice(0, 2);
    const totalWaste = r.tips.reduce((s, t) => s + t.wasteMl, 0);
    const pctOf = (km) => (r.km > 0 ? km / r.km * 100 : 0);
    const kmGood = r.segments.filter((s) => s.rating === "good").reduce((s, x) => s + x.km, 0);

    const stretchCard = (s, showTips) => `
      <div class="stretch ${s.rating}" data-stretch="${s.id}" role="button">
        <div class="head"><b>${clock(s.t0)}–${clock(s.t1)} · ${fKm(s.km)}</b><span class="tag ${s.rating}">${RATING_TEXT[s.rating]}</span></div>
        <div class="small muted">km ${s.km0.toFixed(1)}–${(s.km0 + s.km).toFixed(1)} · ${s.kmpl ? f1(s.kmpl) + " km/L" : "standing"} (expected ~${f1(s.ref)}) · avg ${f0(s.vMov)} km/h moving${s.extraG > 0 && s.rating !== "good" ? ` · <b style="color:var(--poor)">+${fMl(ml(s.extraG))}</b>` : ""}</div>
        ${showTips ? `<ul>${s.causes.map((c) => `<li>${esc(c.text)}${c.ml >= 1 ? ` <span class="muted">(${fMl(c.ml)})</span>` : ""}</li>`).join("")}</ul>
        ${s.causes.length ? `<div class="tipline">${esc(s.causes[0].tip)}</div>` : ""}` :
        s.good.length ? `<div class="small" style="margin-top:4px;color:var(--good)">${esc(s.good.join(" · "))}</div>` : ""}
      </div>`;

    $("#report").innerHTML = `
      <div class="card">
        <div class="ring-wrap">
          <div class="ring"><svg viewBox="0 0 100 100"><circle cx="50" cy="50" r="42" fill="none" stroke="var(--card2)" stroke-width="10"/>
            <circle cx="50" cy="50" r="42" fill="none" stroke="var(--${rating})" stroke-width="10" stroke-linecap="round" stroke-dasharray="${circ * r.score / 100} ${circ}"/></svg><b class="num">${r.score}</b></div>
          <div class="grow">
            <div class="label">Drive score</div>
            <div class="mid num">${r.kmpl ? f1(r.kmpl) : "–"}<small>km/L</small></div>
            <div class="small muted">Expected ~${f1(r.expectedKmpl)} km/L for this route and traffic. ${Math.round(pctOf(kmGood))}% of the distance was efficient.</div>
          </div>
        </div>
        <div class="grid four" style="margin-top:12px">
          <div class="stat"><span>Distance</span><b>${fKm(r.km)}</b></div>
          <div class="stat"><span>Time</span><b>${fDur(r.durS)}</b></div>
          <div class="stat"><span>Fuel used</span><b>${r.fuelL < 1 ? fMl(r.fuelL * 1000) : f1(r.fuelL) + " L"}</b></div>
          <div class="stat"><span>Cost</span><b>${money(r.cost) || "–"}</b></div>
          <div class="stat"><span>Avg moving speed</span><b>${f0(r.movingSpeed)} km/h</b></div>
          <div class="stat"><span>Top speed</span><b>${f0(r.vmax)} km/h</b></div>
          <div class="stat"><span>Standing still</span><b>${fDur(r.idleS)}</b></div>
          <div class="stat"><span>Coasted on zero fuel</span><b>${fKm(r.coastKm)}</b></div>
        </div>
      </div>

      <div class="card">
        <h2>Route</h2>
        ${r.hasGps ? `<div class="map tall" id="r-map"></div>` : `<p class="small muted" style="margin-top:0">No GPS in this log (recorded before this app, or location was off), so there's no map. The stretches are shown by distance.</p>`}
        <div class="label" style="margin-top:12px">Efficiency along the way</div>
        <div class="ribbon">${r.segments.map((s) => `<i class="${s.rating}-c" style="flex:${Math.max(0.02, s.km)}" title="${f1(s.kmpl)} km/L"></i>`).join("")}</div>
        <div class="row between small muted"><span>Start ${when ? fClock(when) : ""}</span><span>${fKm(r.km)}</span></div>
        ${r.hasGps ? `<button class="btn block route" id="r-gmaps"><svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M12 21s-7-6.2-7-11.5A7 7 0 0 1 19 9.5C19 14.8 12 21 12 21z"/><circle cx="12" cy="9.5" r="2.5"/></svg>Open this route in Google Maps</button>` : ""}
        <div class="legend"><span><i class="good-c"></i>Efficient</span><span><i class="fair-c"></i>Average</span><span><i class="poor-c"></i>Inefficient</span>${r.events.length ? `<span>● events: tap for details</span>` : ""}</div>
      </div>

      ${bad.length ? `<div class="card"><h2>Where fuel was lost</h2>
        <p class="small muted" style="margin:0">Stretches that used more than expected, biggest first. Tap one to see it on the map.</p>
        ${bad.slice(0, 5).map((s) => stretchCard(s, true)).join("")}</div>` :
        `<div class="card"><h2>Where fuel was lost</h2><p class="muted" style="margin:0">Nowhere worth mentioning. Every stretch was close to or better than expected.</p></div>`}

      ${best.length ? `<div class="card"><h2>Best stretches</h2>${best.map((s) => stretchCard(s, false)).join("")}</div>` : ""}

      <div class="card"><h2>How to improve</h2>
        ${r.tips.length ? r.tips.map((t) => `<div class="tip"><div class="row between"><b>${esc(t.title)}</b>${t.wasteMl >= 1 ? `<span class="save small">save ~${fMl(t.wasteMl)}${t.cost >= 0.5 ? " · " + money(t.cost) : ""}</span>` : ""}</div>
          <div class="small" style="margin-top:4px">${esc(t.text)}</div></div>`).join("") : `<p class="muted" style="margin:0">Smooth drive: no harsh acceleration, hard braking or long idling found.</p>`}
        ${totalWaste >= 5 ? `<p class="small muted" style="margin-bottom:0">Together about ${fMl(totalWaste)} on this drive (${Math.round(totalWaste / (r.fuelL * 1000) * 100)}% of the fuel used).</p>` : ""}
      </div>

      <div class="card">
        <div class="seg-tabs" id="chart-tabs">
          <button data-m="v" class="${chartMetric === "v" ? "on" : ""}">Speed</button>
          <button data-m="kmpl" class="${chartMetric === "kmpl" ? "on" : ""}">km/L</button>
          <button data-m="rpm" class="${chartMetric === "rpm" ? "on" : ""}">RPM</button>
          <button data-m="lph" class="${chartMetric === "lph" ? "on" : ""}">L/h</button>
        </div>
        <canvas class="chart" id="r-chart"></canvas>
        <div class="small muted" id="r-chart-read" style="min-height:20px"></div>
      </div>

      ${r.events.length ? `<div class="card"><h2>Events</h2><div class="tbl-wrap"><table class="tbl">
        <tr><th>Time</th><th style="text-align:left">What</th><th style="text-align:left">Detail</th></tr>
        ${r.events.map((e) => `<tr><td>${clock(e.t0)}</td><td style="text-align:left"><span style="color:var(${EVENT_INFO[e.type][1]})">●</span> ${EVENT_INFO[e.type][0]}</td><td style="text-align:left">${esc(eventText(e))}</td></tr>`).join("")}
        </table></div></div>` : ""}

      <div class="card"><h2>Engine</h2>
        ${r.notes.map((n) => `<div class="note"><i class="dot ${n.level === "warn" ? "warn" : "ok"}" style="margin-top:7px"></i><div class="small">${esc(n.text)}</div></div>`).join("") || `<p class="small muted">Nothing to report.</p>`}
        ${!isNaN(r.fuelLevelStart) ? `<div class="note"><i class="dot" style="margin-top:7px"></i><div class="small">Tank ${f0(r.fuelLevelStart)}% → ${f0(r.fuelLevelEnd)}%.</div></div>` : ""}
      </div>

      <div class="card"><details><summary>All ${r.stretches.length} stretches</summary>
        ${r.stretches.map((s) => stretchCard(s, s.rating !== "good")).join("")}</details></div>
      <p class="small muted" style="text-align:center">${esc(r.name)} · ${r.rows} readings · ${esc(r.fuelLabel)}</p>`;

    if (r.hasGps) {
      drawReportMap(r, clock);
      $("#r-gmaps").onclick = () => {
        const pts = r.segments.flatMap((sg) => sg.coords);
        const ll = (p) => `${p[0].toFixed(5)},${p[1].toFixed(5)}`;
        // Google Maps on a phone uses only about 3 waypoints, and spreading them by time put them in traffic
        // jams and car parks. Pick the 3 points where the drive strays furthest from the route so far, so Maps
        // picks the same roads.
        const keep = [0, pts.length - 1];
        const off = (p, s, e) => {
          const k = Math.cos(s[0] * Math.PI / 180), ax = s[1] * k, ay = s[0], dx = e[1] * k - ax, dy = e[0] - ay;
          const px = p[1] * k - ax, py = p[0] - ay, l2 = dx * dx + dy * dy;
          const u = l2 ? Math.max(0, Math.min(1, (px * dx + py * dy) / l2)) : 0;
          return Math.hypot(px - u * dx, py - u * dy);
        };
        for (let n = 0; n < 3; n++) {
          keep.sort((x, y) => x - y);
          let best = 0.0004, bi = -1;      // about 40 m
          for (let s = 0; s < keep.length - 1; s++)
            for (let i = keep[s] + 1; i < keep[s + 1]; i++) { const d = off(pts[i], pts[keep[s]], pts[keep[s + 1]]); if (d > best) { best = d; bi = i; } }
          if (bi < 0) break;
          keep.push(bi);
        }
        keep.sort((x, y) => x - y);
        const way = keep.slice(1, -1).map((i) => ll(pts[i]));
        const url = `https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=${ll(pts[0])}&destination=${ll(pts[pts.length - 1])}` +
          (way.length ? `&waypoints=${encodeURIComponent(way.join("|"))}` : "");
        N ? N.openUrl(url) : window.open(url);
      };
    }
    $$("[data-stretch]").forEach((el) => el.addEventListener("click", () => focusStretch(+el.dataset.stretch)));
    $$("#chart-tabs button").forEach((b) => b.addEventListener("click", () => {
      chartMetric = b.dataset.m;
      $$("#chart-tabs button").forEach((x) => x.classList.toggle("on", x === b));
      drawChart(r, clock);
    }));
    drawChart(r, clock);
  }

  function drawReportMap(r, clock) {
    if (!window.L) return;
    repMap = L.map("r-map", { zoomControl: false });
    tiles(repMap).addTo(repMap);
    const col = { good: css("--good"), fair: css("--fair"), poor: css("--poor") };
    const all = [];
    repLayers = r.segments.map((s, k) => {
      if (s.coords.length < 2) return null;
      all.push(...s.coords);
      return L.polyline(s.coords, { color: col[s.rating], weight: 6, opacity: .95, lineCap: "round" }).addTo(repMap)
        .bindPopup(`<b>${clock(s.t0)}–${clock(s.t1)}</b><br>${s.kmpl ? f1(s.kmpl) + " km/L" : "standing"} (expected ~${f1(s.ref)})<br>avg ${f0(s.vMov)} km/h moving`);
    });
    r.events.forEach((e) => {
      if (!e.pos) return;
      L.circleMarker(e.pos, { radius: 7, color: "#fff", weight: 2, fillColor: css(EVENT_INFO[e.type][1]), fillOpacity: 1 })
        .addTo(repMap).bindPopup(`<b>${EVENT_INFO[e.type][0]}</b> · ${clock(e.t0)}<br>${esc(eventText(e))}`);
    });
    if (all.length) {
      const flag = (ll, label, color) => L.circleMarker(ll, { radius: 9, color: "#fff", weight: 3, fillColor: color, fillOpacity: 1 }).addTo(repMap).bindTooltip(label);
      flag(all[0], "Start " + clock(0), "#111");
      flag(all[all.length - 1], "End " + clock(r.durS), css("--accent"));
      repMap.fitBounds(L.latLngBounds(all), { padding: [20, 20] });
    }
    // the report is laid out after this runs: size the map again once it's on screen
    setTimeout(() => { if (!repMap) return; repMap.invalidateSize(); if (all.length) repMap.fitBounds(L.latLngBounds(all), { padding: [20, 20] }); }, 250);
  }

  function focusStretch(id) {
    const s = rep && rep.stretches.find((x) => x.id === id);
    if (!s || !repMap) return;
    const pts = s.segs.flatMap((k) => rep.segments[k].coords);
    if (pts.length < 2) return;
    $("#r-map").scrollIntoView({ behavior: "smooth", block: "center" });
    repMap.fitBounds(L.latLngBounds(pts), { padding: [30, 30], maxZoom: 17 });
    const hl = L.polyline(pts, { color: "#fff", weight: 12, opacity: .55 }).addTo(repMap);
    setTimeout(() => repMap && repMap.removeLayer(hl), 2500);
  }

  function drawChart(r, clock, cursorX) {
    const cv = $("#r-chart");
    if (!cv) return;
    const dpr = window.devicePixelRatio || 1, w = cv.clientWidth, h = cv.clientHeight;
    cv.width = w * dpr; cv.height = h * dpr;
    const c = cv.getContext("2d");
    c.scale(dpr, dpr);
    const s = r.series, ys = s[chartMetric];
    const pad = { l: 38, r: 6, t: 8, b: 20 }, pw = w - pad.l - pad.r, ph = h - pad.t - pad.b;
    const t0 = s.t[0], t1 = s.t[s.t.length - 1] || 1;
    const X = (t) => pad.l + (t - t0) / Math.max(1, t1 - t0) * pw;
    let ymax = Math.max(1, ...ys.filter((y) => y != null));
    if (chartMetric === "kmpl") ymax = Math.min(ymax, 30);
    const stepY = [1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000].find((x) => ymax / x <= 4) || 1000;
    ymax = Math.ceil(ymax / stepY) * stepY;
    const Y = (y) => pad.t + ph - Math.min(y, ymax) / ymax * ph;
    const band = { good: css("--good-bg"), fair: css("--fair-bg"), poor: css("--poor-bg") };
    r.segOfT.forEach(([a, b, rt]) => { c.fillStyle = band[rt]; c.fillRect(X(a), pad.t, Math.max(1, X(b) - X(a)), ph); });
    c.strokeStyle = css("--line"); c.fillStyle = css("--muted"); c.font = "11px system-ui"; c.lineWidth = 1;
    for (let y = 0; y <= ymax; y += stepY) {
      c.beginPath(); c.moveTo(pad.l, Y(y)); c.lineTo(w - pad.r, Y(y)); c.stroke();
      c.textAlign = "right"; c.fillText(String(y), pad.l - 6, Y(y) + 4);
    }
    const ticks = 4;
    c.textAlign = "center";
    for (let k = 0; k <= ticks; k++) { const t = t0 + (t1 - t0) * k / ticks; c.fillText(clock(t), Math.min(w - 20, Math.max(pad.l + 14, X(t))), h - 5); }
    c.strokeStyle = css("--text"); c.lineWidth = 1.6; c.beginPath();
    let pen = false;
    for (let i = 0; i < ys.length; i++) {
      if (ys[i] == null) { pen = false; continue; }
      const x = X(s.t[i]), y = Y(ys[i]);
      if (pen) c.lineTo(x, y); else c.moveTo(x, y);
      pen = true;
    }
    c.stroke();
    const unit = { v: "km/h", kmpl: "km/L", rpm: "rpm", lph: "L/h" }[chartMetric];
    if (cursorX != null) {
      const t = t0 + (cursorX - pad.l) / pw * (t1 - t0);
      let i = 0;
      while (i < s.t.length - 1 && s.t[i] < t) i++;
      c.strokeStyle = css("--accent"); c.lineWidth = 1; c.beginPath(); c.moveTo(X(s.t[i]), pad.t); c.lineTo(X(s.t[i]), pad.t + ph); c.stroke();
      $("#r-chart-read").textContent = `${clock(s.t[i])}: ${ys[i] == null ? "standing" : (chartMetric === "rpm" ? Math.round(ys[i]) : (+ys[i]).toFixed(1)) + " " + unit} · ${Math.round(s.v[i])} km/h`;
    } else {
      $("#r-chart-read").textContent = `Background colour = how efficient each stretch was. Touch the chart to read values.`;
    }
    cv.onpointerdown = cv.onpointermove = (e) => { if (e.buttons || e.pointerType === "touch") drawChart(r, clock, e.offsetX); };
  }

  // ------------------------------------------------------------------ health
  const DTC = {
    P0010: "Intake camshaft timing actuator circuit (bank 1)", P0011: "Intake cam timing over-advanced", P0012: "Intake cam timing over-retarded",
    P0101: "Airflow (MAF) sensor range/performance", P0102: "Airflow (MAF) sensor low", P0128: "Thermostat: coolant below regulating temperature",
    P0130: "O2 sensor circuit (bank 1, sensor 1)", P0171: "System too lean (bank 1)", P0172: "System too rich (bank 1)",
    P0300: "Random/multiple misfire", P0301: "Misfire cylinder 1", P0302: "Misfire cylinder 2", P0303: "Misfire cylinder 3", P0304: "Misfire cylinder 4",
    P0420: "Catalyst efficiency below threshold (bank 1)", P0442: "EVAP small leak", P0455: "EVAP large leak", P0456: "EVAP very small leak",
    P0500: "Vehicle speed sensor", P0562: "System voltage low", P0700: "Gearbox control system (see gearbox codes)",
  };
  let healthBusy = false;
  $("#health-run").onclick = () => {
    if (!N) { toast("The health check needs the Android app."); return; }
    healthBusy = true;
    $("#health-run").disabled = true;
    $("#health-out").innerHTML = `<div class="card"><div class="spinner"></div><p class="muted" style="text-align:center">Reading the engine computer… (about 20 s)</p></div>`;
    N.runHealth();
  };
  function renderHealth(h) {
    healthBusy = false;
    $("#health-run").disabled = false;
    if (!h.ok) { $("#health-out").innerHTML = `<div class="card"><div class="coach bad">${ICON_SVG.warn}<span>${esc(h.error)}</span></div></div>`; return; }
    const codes = (label, list) => {
      if (list == null) return `<div class="note"><i class="dot" style="margin-top:7px"></i><div><b>${label}:</b> no reply</div></div>`;
      if (!list.length) return `<div class="note"><i class="dot ok" style="margin-top:7px"></i><div><b>${label}:</b> none</div></div>`;
      return `<div class="note"><i class="dot bad" style="margin-top:7px"></i><div><b>${label}:</b> ${list.map((c) => `<br><span class="num">${esc(c)}</span> <span class="muted">${esc(DTC[c] || "")}</span>`).join("")}</div></div>`;
    };
    const fails = (h.mode06 || []).filter((t) => t.result === "FAIL");
    const volt = parseFloat(h.volts);
    $("#health-out").innerHTML = `
      <div class="card">
        <div class="row between"><h2 style="margin:0">Result</h2><span class="small muted">${esc(h.time)}</span></div>
        <div class="coach ${h.mil ? "bad" : "good"}">${h.mil ? ICON_SVG.warn : ICON_SVG.good}<span>Check-engine light ${h.mil ? "ON" : "off"}</span></div>
        <div style="margin-top:10px">${codes("Stored codes", h.stored)}${codes("Pending codes", h.pending)}${codes("Permanent codes", h.permanent)}</div>
        <div class="note"><i class="dot ${volt < 12.4 ? "warn" : "ok"}" style="margin-top:7px"></i><div><b>Battery:</b> ${esc(h.volts)}${volt < 12.4 ? " <span class='muted'>(engine off, a healthy battery shows 12.4–12.7 V; with the engine running, 13.5–14.7 V means it's charging)</span>" : volt >= 13.2 ? " <span class='muted'>(charging)</span>" : ""}</div></div>
      </div>
      <div class="card"><h2>Self-tests (readiness)</h2>
        ${(h.monitors || []).map((m) => `<div class="row between" style="padding:6px 0;border-top:1px solid var(--line)"><span>${esc(m.name)}</span><span class="tag ${m.complete ? "good" : "fair"}">${m.complete ? "complete" : "not yet"}</span></div>`).join("")}
        ${(h.monitors || []).some((m) => !m.complete) ? `<p class="small muted" style="margin-bottom:0">"Not yet" isn't a fault: the car hasn't finished that test since codes were last cleared. The catalyst and O2 tests need about 10 minutes of steady 60–90 km/h driving.</p>` : ""}
      </div>
      <div class="card"><h2>On-board tests</h2>
        <p class="small" style="margin-top:0">${fails.length ? `<b style="color:var(--poor)">${fails.length} failed</b>: ${fails.map((t) => esc(t.name || "MID " + t.mid)).join(", ")}` : "No failed tests."} ${(h.mode06 || []).filter((t) => t.result === "not run").length} not run yet.</p>
        <details><summary>All results</summary><div class="tbl-wrap"><table class="tbl"><tr><th>Test</th><th>TID</th><th>Value</th><th>Min</th><th>Max</th><th>Result</th></tr>
        ${(h.mode06 || []).map((t) => `<tr><td>${esc(t.name || "MID " + t.mid)}</td><td>${t.tid}</td><td>${t.value}</td><td>${t.min}</td><td>${t.max}</td><td>${esc(t.result)}</td></tr>`).join("")}</table></div></details>
      </div>
      <div class="card"><details><summary>Full report</summary><pre class="raw">${esc(h.text)}</pre></details>
        <p class="small muted" style="margin-bottom:0">Saved as ${esc((h.files || []).join(" and "))} in the logs folder (contains the VIN: keep it private).</p></div>`;
  }


  // ------------------------------------------------------------------ car mode
  let carOn = false, carPanel = "dash", inPip = false, perms = {};
  const SVG = (d, w) => `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="${w || 2.1}" stroke-linecap="round" stroke-linejoin="round">${d}</svg>`;
  const P_PHONE = '<path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2"/>';
  const P_SPEAK = '<path d="M4 9h4l5-4v14l-5-4H4zM16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12"/>';
  const P_REPLY = '<path d="M10 8l-6 5 6 5M4 13h11a5 5 0 0 1 5 5v1"/>';
  const P_MIC = '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/>';
  function loadPerms() { if (N && N.perms) { try { perms = JSON.parse(N.perms()); } catch (e) { /* keep */ } } return perms; }

  function enterCar() {
    if (carOn) return;
    carOn = true;
    if (reportOpen) closeReport();
    $("#v-car").classList.remove("hidden");
    if (N) N.carMode(true);
    loadPerms(); renderNavChips(); carShow("dash"); carRender(); pollMedia(); pollNav(); pollInbox(true);
  }
  function exitCar(quiet) {
    if (!carOn) return;
    carOn = false;
    $("#v-car").classList.add("hidden");
    $("#incoming").classList.add("hidden");
    $("#callbar").classList.add("hidden");
    $("#msg-banner").classList.add("hidden");
    callShown = "";
    cancelConfirm();
    if (N) N.carMode(false);
    if (!quiet && view === "drive") { lastIdleHtml = ""; renderLive(); }
  }
  function carShow(p) {
    carPanel = p;
    $$(".car-panel").forEach((el) => el.classList.toggle("hidden", el.id !== "cp-" + p));
    $$("#dock [data-car]").forEach((b) => b.classList.toggle("on", b.dataset.car === p));
    if (p === "phone") renderPhone();
    if (p === "msgs") renderMsgs();
  }
  $("#car-enter").onclick = enterCar;
  $$("#dock [data-car]").forEach((b) => { b.onclick = () => carShow(b.dataset.car); });
  $$("#dock [data-act]").forEach((b) => {
    b.onclick = () => {
      const a = b.dataset.act;
      if (a === "exit") return exitCar();
      if (!N) return toast("Needs the Android app.");
      if (a === "maps") N.openMaps(); else if (a === "music") N.openMusic(); else if (a === "mic") N.voice("", "");
    };
  });
  $("#cd-start").onclick = () => {
    if (!N) return toast("Recording needs the Android app.");
    startClicked = Date.now(); N.startDrive(); carRender();
    $("#cd-end").disabled = false; $("#cd-end").textContent = "End trip";
  };
  endButton($("#cd-end"));
  $("#cn-live").onclick = () => N && N.openMaps();
  $("#cn-say").onclick = () => (N ? N.voice("nav", "Where to?") : toast("Needs the Android app."));

  function carRender() {
    if (!carOn && !inPip) return;
    const s = st, v = s.v || {}, rec = isRec(s.state), spd = v.SPEED || 0;
    let inst = "", ok = null;
    if (rec && spd > 3 && s.ikmpl != null) { inst = `${s.ikmpl >= 99 ? "99+" : f1(s.ikmpl)} km/L`; ok = s.ikmpl / A.refKmpl(spd, A.FUELS[S.fuel]); }
    else if (rec && s.lph != null) inst = `${f1(s.lph)} L/h`;
    if (inPip) {
      $("#pp-speed").textContent = rec ? f0(spd) : "–";
      $("#pp-kmpl").textContent = inst;
      $("#pp-kmpl").style.color = ok == null ? "" : ok >= 0.95 ? "var(--good)" : ok >= 0.7 ? "var(--fair)" : "var(--poor)";
      $("#pp-nav").textContent = navLive ? [nav.title, nav.text].filter(Boolean).join(" · ") :
        rec ? `${fKm(s.km || 0)}${s.kmpl ? " · " + f1(s.kmpl) + " km/L average" : ""}` : "Not recording";
      $("#pp-song").textContent = np.title ? `♪ ${np.title}${np.artist ? " · " + np.artist : ""}` : "";
      return;
    }
    $("#cd-rec").classList.toggle("hidden", !rec);
    $("#cd-idle").classList.toggle("hidden", rec);
    if (rec) {
      $("#cd-time").textContent = fElapsed(s.elapsed || 0);
      $("#cd-km").textContent = fKm(s.km || 0);
      $("#cd-speed").textContent = f0(spd);
      $("#cd-slabel").textContent = s.gear ? `km/h · gear ${s.gear}` : "km/h";
      if (spd > 3 && s.ikmpl != null) {
        $("#cd-ilabel").textContent = "Right now";
        $("#cd-inst").innerHTML = `${s.ikmpl >= 99 ? "99+" : f1(s.ikmpl)}<small>km/L</small>`;
        $("#cd-meter").style.width = Math.min(100, ok * 70) + "%";
        $("#cd-meter").style.background = ok >= 0.95 ? "var(--good)" : ok >= 0.7 ? "var(--fair)" : "var(--poor)";
      } else {
        $("#cd-ilabel").textContent = "Standing";
        $("#cd-inst").innerHTML = `${s.lph != null ? f1(s.lph) : "–"}<small>L/h</small>`;
        $("#cd-meter").style.width = "0";
      }
      const c = s.state === "reconnecting" ? ["bad", s.msg] : coach(s);
      const ce = $("#cd-coach");
      ce.className = c ? "coach " + c[0] : "coach hidden";
      if (c && ce.dataset.t !== c[1]) { ce.dataset.t = c[1]; ce.innerHTML = `${c[0] === "good" ? ICON_SVG.good : ICON_SVG.warn}<span>${esc(c[1])}</span>`; }
      $("#cd-avg").textContent = s.kmpl ? `${f1(s.kmpl)} km/L` : "–";
      $("#cd-fuel").textContent = fMl((s.fuelL || 0) * 1000);
      $("#cd-cost").innerHTML = money((s.fuelL || 0) * S.price) || "–";
    } else {
      const busy = s.state === "connecting" || s.state === "stopping" || (Date.now() - startClicked < 2500 && s.state !== "error");
      $("#cd-start").classList.toggle("hidden", busy);
      $("#cd-spin").classList.toggle("hidden", !busy);
      $("#cd-msg").textContent = busy ? s.msg || "Starting…" :
        s.msg || (N && N.carConnected && N.carConnected() ? "Car connected. Plug in the vLinker, or tap Start." : "Plug in the vLinker, or tap Start.");
    }
    $("#cn-live").classList.toggle("hidden", !navLive);
    $("#cn-idle").classList.toggle("hidden", navLive);
    if (navLive) { $("#cn-title").textContent = nav.title || ""; $("#cn-text").textContent = nav.text || ""; $("#cn-sub").textContent = nav.sub || ""; }
  }

  // ---- calls
  let call = { state: "none" }, callShown = "";
  function pollCall() {
    if (!N || !N.call) return;
    try { call = JSON.parse(N.call()); } catch (e) { return; }
    const key = `${call.state}|${call.name}|${carOn}`;
    if (key !== callShown) {
      callShown = key;
      const ring = carOn && call.state === "ringing", act = carOn && call.state === "active";
      $("#incoming").classList.toggle("hidden", !ring);
      $("#callbar").classList.toggle("hidden", !act);
      $("#in-name").textContent = call.name || "Unknown caller";
      $("#cb-name").textContent = call.name || "Call";
    }
    if (call.state === "active" && call.since) $("#cb-time").textContent = fElapsed((Date.now() - call.since) / 1000);
  }
  $("#in-answer").onclick = () => { if (N) N.answerCall(); setTimeout(pollCall, 600); };
  $("#in-decline").onclick = () => { if (N) N.endCall(); setTimeout(pollCall, 600); };
  $("#cb-end").onclick = () => { if (N) N.endCall(); setTimeout(pollCall, 600); };

  function callByName(name) {
    if (!loadPerms().phone) { N.speak("Allow phone access first."); if (!carOn) enterCar(); carShow("phone"); return; }
    const num = name.replace(/[\s-]/g, "");
    if (/^\+?\d{5,15}$/.test(num)) { confirmAction("Calling", name, "Call now", 3, () => N.dial(num)); return; }
    let c = null;
    try { c = JSON.parse(N.findContact(name) || "null"); } catch (e) { /* none */ }
    if (!c) { N.speak(`I couldn't find ${name} in your contacts.`); toast(`No contact matches "${name}"`); return; }
    N.speak(`Calling ${c.name}`);
    confirmAction(`Calling ${c.name}`, c.number, "Call now", 3, () => N.dial(c.number));
  }
  const initials = (n) => (n || "?").split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0].toUpperCase()).join("");
  const CALL_TYPE = { 1: "Incoming", 2: "Outgoing", 3: "Missed", 5: "Declined", 6: "Blocked" };
  function renderPhone() {
    const el = $("#cp-phone");
    if (!N) { el.innerHTML = `<div class="tile">Calls need the Android app.</div>`; return; }
    if (!loadPerms().phone) {
      el.innerHTML = `<div class="tile"><h2>Calls</h2><p class="muted" style="margin-top:0">Allow Drive Assist to see your contacts and recent calls, and to place and answer calls.</p><button class="btn primary" id="ph-allow">Allow</button></div>`;
      $("#ph-allow").onclick = () => N.requestPerms("phone");
      return;
    }
    let fav = [], rec = [];
    try { fav = JSON.parse(N.favourites()); rec = JSON.parse(N.recents()); } catch (e) { /* empty */ }
    el.innerHTML = `
      <div class="tile"><div class="row between" style="margin-bottom:10px"><h2 style="margin:0">Favourites</h2><button class="btn small-btn car-btn" id="ph-say">${SVG(P_MIC, 2.3)}Say a name</button></div>
        ${fav.length ? `<div class="favs">${fav.map((f) => `<button class="fav" data-num="${esc(f.number)}">${/^data:image\//.test(f.photo || "") ? `<img src="${f.photo}" alt="">` : `<span>${esc(initials(f.name))}</span>`}<b>${esc(f.name)}</b></button>`).join("")}</div>`
          : `<p class="small muted" style="margin:0">Star contacts in the Contacts app and they appear here.</p>`}</div>
      <div class="tile"><h2>Recent</h2>${rec.length ? rec.map((r) => `<button class="list-row" data-num="${esc(r.number)}"><span class="ic ${r.type === 3 ? "missed" : ""}">${SVG(P_PHONE)}</span>
          <span class="grow"><b>${esc(r.name || r.number)}</b><span class="small muted">${CALL_TYPE[r.type] || "Call"} · ${esc(fDay(r.date))}, ${esc(fClock(r.date))}</span></span></button>`).join("")
          : `<p class="small muted" style="margin:0">No recent calls.</p>`}</div>`;
    $$("[data-num]", el).forEach((b) => { b.onclick = () => N.dial(b.dataset.num); });
    $("#ph-say").onclick = () => N.voice("call", "Who do you want to call?");
  }

  // ---- messages
  let inbox = [], inboxVer = -1, inboxPrimed = false, bannerMsg = null, bannerTimer = null, replyTo = null;
  const seenMsg = new Set();
  const who = (m) => (m.group && m.convo && m.convo !== m.sender ? `${m.sender} · ${m.convo}` : m.sender || m.convo || "Someone");
  function pollInbox(force) {
    if (!N || !N.inboxVersion) return;
    const ver = N.inboxVersion();
    if (ver === inboxVer && !force) return;
    inboxVer = ver;
    try { inbox = JSON.parse(N.inbox()); } catch (e) { return; }
    const fresh = inbox.filter((m) => m.unread && !seenMsg.has(m.id));
    inbox.forEach((m) => seenMsg.add(m.id));
    if (inboxPrimed && carOn && fresh.length) newMessage(fresh[0]);
    inboxPrimed = true;
    const n = inbox.filter((m) => m.unread).length;
    $("#msg-badge").textContent = n > 9 ? "9+" : String(n);
    $("#msg-badge").classList.toggle("hidden", !n);
    if (carOn && carPanel === "msgs") renderMsgs();
  }
  const speakMsg = (m) => `${who(m)} on ${m.app} says: ${m.text.length > 240 ? m.text.slice(0, 240) + "…" : m.text}`;
  function newMessage(m) {
    bannerMsg = m;
    $("#mb-who").textContent = who(m);
    $("#mb-app").textContent = m.app;
    $("#mb-text").textContent = m.text;
    $("#mb-reply").classList.toggle("hidden", !m.canReply);
    $("#msg-banner").classList.remove("hidden");
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(() => $("#msg-banner").classList.add("hidden"), 15000);
    if (S.announce && call.state === "none") N.speak(speakMsg(m));
  }
  $("#mb-read").onclick = () => { if (bannerMsg && N) { N.speak(speakMsg(bannerMsg)); N.markRead(bannerMsg.id); } };
  $("#mb-reply").onclick = () => { $("#msg-banner").classList.add("hidden"); if (bannerMsg) startReply(bannerMsg); };
  $("#mb-close").onclick = () => $("#msg-banner").classList.add("hidden");

  function readMessages() {
    const un = inbox.filter((m) => m.unread).slice(0, 5);
    if (!un.length) { N.speak("No new messages."); return; }
    N.speak(`${un.length} new message${un.length > 1 ? "s" : ""}. ` + un.map(speakMsg).join(". ") + ". To answer, say reply to, and the name.");
    un.forEach((m) => N.markRead(m.id));
    setTimeout(() => pollInbox(true), 500);
  }
  function findChat(name) {
    const can = inbox.filter((m) => m.canReply);
    if (!name) return can[0] || null;
    const l = name.toLowerCase();
    return can.find((m) => (m.sender || "").toLowerCase() === l || (m.convo || "").toLowerCase() === l) ||
      can.find((m) => (m.sender || "").toLowerCase().includes(l) || (m.convo || "").toLowerCase().includes(l)) || null;
  }
  function replyByVoice(name, text) {
    const m = findChat(name);
    if (!m) { N.speak(name ? `There's no recent chat with ${name} to reply to.` : "There's no message to reply to."); return; }
    if (text) confirmSend(m, text); else startReply(m);
  }
  function startReply(m) {
    if (!N) return;
    if (!m.canReply) { toast("This app doesn't allow replies from notifications."); return; }
    replyTo = m;
    N.voice("reply", `Reply to ${who(m)}`);
  }
  function confirmSend(m, text) {
    confirmAction(`Reply to ${who(m)}`, `"${text}"`, "Send", 5, () => {
      const ok = N.reply(m.id, text);
      toast(ok ? "Sent" : "Couldn't send. Open the chat to reply.");
      N.speak(ok ? "Sent." : "Sorry, that didn't send.");
      setTimeout(() => pollInbox(true), 600);
    });
  }
  function renderMsgs() {
    const el = $("#cp-msgs");
    if (N && !loadPerms().notif) {
      el.innerHTML = `<div class="tile"><h2>Messages</h2><p class="muted" style="margin-top:0">Turn on notification access so Drive Assist can show WhatsApp, SMS and other chat messages, read them aloud and send replies.</p><button class="btn primary" id="ms-allow">Allow</button></div>`;
      $("#ms-allow").onclick = () => N.openNotificationAccess();
      return;
    }
    if (!inbox.length) { el.innerHTML = `<div class="tile"><h2>Messages</h2><p class="muted" style="margin:0">No messages yet. New WhatsApp, SMS and other chat messages show up here as they arrive.</p></div>`; return; }
    el.innerHTML = `<div class="tile"><div class="row between" style="margin-bottom:6px"><h2 style="margin:0">Messages</h2><button class="btn small-btn car-btn" id="ms-read">${SVG(P_SPEAK)}Read new</button></div>
      ${inbox.map((m) => `<div class="msg ${m.unread ? "unread" : ""}"><div class="grow" style="min-width:0"><div class="row between"><b>${esc(who(m))}</b><span class="small muted" style="white-space:nowrap">${esc(m.app)} · ${esc(fClock(m.when))}</span></div>
        <div class="small msg-text">${esc(m.text)}</div></div>
        <div class="msg-acts"><button class="iconbtn" data-say="${esc(m.id)}" aria-label="Read aloud">${SVG(P_SPEAK)}</button>${m.canReply ? `<button class="iconbtn" data-reply="${esc(m.id)}" aria-label="Reply">${SVG(P_REPLY)}</button>` : ""}</div></div>`).join("")}</div>`;
    const byId = (id) => inbox.find((m) => m.id === id);
    $("#ms-read").onclick = readMessages;
    $$("[data-say]", el).forEach((b) => { b.onclick = () => { const m = byId(b.dataset.say); if (m) { N.speak(speakMsg(m)); N.markRead(m.id); setTimeout(() => pollInbox(true), 500); } }; });
    $$("[data-reply]", el).forEach((b) => { b.onclick = () => { const m = byId(b.dataset.reply); if (m) startReply(m); }; });
  }

  // ---- "Send · 5" confirmation for things said by voice, so a misheard message can be stopped
  let confirmTimer = null, confirmGo = null;
  function confirmAction(title, body, goLabel, secs, go) {
    cancelConfirm();
    $("#cf-title").textContent = title;
    $("#cf-body").textContent = body;
    $("#confirm").classList.remove("hidden");
    let left = secs;
    const label = () => { $("#cf-go").textContent = `${goLabel} · ${left}`; };
    label();
    confirmGo = () => { cancelConfirm(); go(); };
    confirmTimer = setInterval(() => { left -= 1; if (left <= 0) confirmGo(); else label(); }, 1000);
  }
  function cancelConfirm() {
    clearInterval(confirmTimer);
    confirmTimer = null; confirmGo = null;
    $("#confirm").classList.add("hidden");
  }
  $("#cf-go").onclick = () => confirmGo && confirmGo();
  $("#cf-cancel").onclick = cancelConfirm;

  function onVoice(payload) {
    let o;
    try { o = JSON.parse(payload); } catch (e) { o = { tag: "", text: payload }; }
    if (typeof o !== "object" || o == null) o = { tag: "", text: String(payload) };
    const text = String(o.text || "").trim();
    if (!text) return;
    if (o.tag === "reply" && replyTo) confirmSend(replyTo, text);
    else if (o.tag === "call") callByName(text.replace(/^(call|phone|ring|dial)\s+/i, ""));
    else if (o.tag === "nav") { const d = resolvePlace(text.replace(/^(navigate|take me|go|drive)( to)?\s+/i, "")); N.navigate(d); toast(`Navigating to ${d}`); }
    else handleVoice(text);
  }

  // ------------------------------------------------------------------ settings
  function renderSettings() {
    $("#s-fuel").value = S.fuel; $("#s-price").value = S.price; $("#s-currency").value = S.currency; $("#s-mass").value = S.mass;
    $("#s-autoStart").checked = !!S.autoStart; $("#s-musicOnStart").checked = !!S.musicOnStart; $("#s-keepScreen").checked = !!S.keepScreen;
    $("#s-speakSummary").checked = !!S.speakSummary; $("#s-slopeHint").checked = !!S.slopeHint; $("#s-home").value = S.home || ""; $("#s-work").value = S.work || "";
    $("#s-dir").textContent = S.dir || (N ? "" : "(browser: files you open)");
    $("#s-import").classList.toggle("hidden", !N);
    $("#s-priceMode").value = S.priceMode || "daily";
    $("#s-priceCityFixed").value = S.priceCityFixed || "";
    $("#s-price-now").classList.toggle("hidden", !N);
    $("#s-price-sub").textContent = priceLine();
    ["carAutoOpen", "carOnDrive", "dnd", "announce", "autoReply"].forEach((k) => { $("#s-" + k).checked = !!S[k]; });
    $("#s-carOrientation").value = S.carOrientation; $("#s-carMaps").value = S.carMaps;
    $("#s-autoReplyText").value = S.autoReplyText || "";
    $("#s-ar-row").classList.toggle("hidden", !S.autoReply);
    loadPerms();
    let bt = null;
    try { const raw = N ? N.btDevices() : null; bt = raw ? JSON.parse(raw) : null; } catch (e) { /* none */ }
    const sel = $("#s-carBt");
    sel.classList.toggle("hidden", !bt);
    $("#s-bt-allow").classList.toggle("hidden", !!bt || !N);
    if (bt) {
      if (S.carBt && !bt.some((d) => d.address === S.carBt)) bt.push({ name: S.carBtName || S.carBt, address: S.carBt });
      sel.innerHTML = `<option value="">None</option>` + bt.map((d) => `<option value="${esc(d.address)}">${esc(d.name)}</option>`).join("");
      sel.value = S.carBt || "";
    }
    $("#s-bt-sub").textContent = S.carBt ? `Car mode opens when the phone connects to ${S.carBtName || "it"}` :
      bt ? "Pick your car stereo from the paired Bluetooth devices" : "Allow Bluetooth to pick your car stereo";
    $("#s-ov-sub").textContent = perms.overlay || !N ? "" : "Needs \"Display over other apps\" below; without it you get a notification to tap";
    $("#s-carMaps-sub").textContent = {
      panel: perms.overlay || !N ? "Music controls along the bottom, a floating mic, Expand and Minimize" : "Needs \"Display over other apps\" below; until then the floating dashboard is used",
      pip: "A small window with speed, km/L, the next turn and the song",
      split: "Maps and Drive Assist side by side (Android's split screen)",
    }[S.carMaps] || "";
    const P = [
      ["notif", "Notification access", "Song details, Google Maps' next turn, messages and calls", () => N.openNotificationAccess()],
      ["phone", "Phone and contacts", "Favourites, recent calls, \"call …\" and answering calls", () => N.requestPerms("phone")],
      ["bt", "Nearby devices (Bluetooth)", "Noticing when the car stereo connects", () => N.requestPerms("bt")],
      ["dnd", "Do Not Disturb access", "Silencing other notifications in car mode", () => N.requestPerms("dnd")],
      ["overlay", "Display over other apps", "Opening car mode by itself when the car connects", () => N.requestPerms("overlay")],
      ["location", "Location", "The route map, and the fuel price for your city", () => N.requestPerms("location")],
      ["mic", "Microphone", "The floating mic over Google Maps listens without leaving Maps", () => N.requestPerms("mic")],
    ];
    $("#s-perms").innerHTML = !N ? `<p class="small muted" style="margin:0">Only in the Android app.</p>` : P.map((p, i) => `<div class="perm"><div class="grow"><div>${p[1]}</div><div class="small muted">${p[2]}</div></div>
      ${perms[p[0]] ? `<span class="tag good">On</span>` : `<button class="btn primary small-btn" data-perm="${i}">Allow</button>`}</div>`).join("");
    $$("[data-perm]").forEach((b) => { b.onclick = () => P[+b.dataset.perm][3](); });
  }
  /** "₹102.12 in New Delhi, updated today", plus the last try if it failed after that. */
  function priceLine() {
    const ok = S.priceDate ? `${S.currency}${(+S.price).toFixed(2)} in ${S.priceCity}, ${S.priceDate === todayKey() ? "updated today" : "updated " + S.priceDate}` : "";
    const failed = S.priceStatus && !/^\d/.test(S.priceStatus) && S.priceStatusDate >= (S.priceDate || "") ? S.priceStatus : "";
    if (ok && failed) return `${ok}. Last try: ${failed}`;
    return ok || failed || (S.priceCityFixed ? `Petrol price in ${S.priceCityFixed}` : "Petrol price for the city you're in");
  }
  const todayKey = () => { const d = new Date(), p2 = (n) => String(n).padStart(2, "0"); return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}`; };
  let priceAsked = false;
  $("#s-price-now").onclick = () => {
    if (!N) return toast("Needs the Android app.");
    priceAsked = true; $("#s-price-sub").textContent = "Updating…"; N.fuelPriceNow();
  };
  $("#s-carBt").addEventListener("change", (e) => {
    S.carBt = e.target.value; S.carBtName = S.carBt ? e.target.selectedOptions[0].textContent : "";
    saveSettings("carBt", "carBtName"); renderSettings();
  });
  $("#s-bt-allow").onclick = () => N && N.requestPerms("bt");
  ["carOrientation", "carMaps"].forEach((k) => $("#s-" + k).addEventListener("change", (e) => { S[k] = e.target.value; saveSettings(k); if (carOn && N) N.carMode(true); renderSettings(); }));
  $("#s-priceMode").addEventListener("change", (e) => {
    S.priceMode = e.target.value; saveSettings("priceMode");
    if (N && S.priceMode !== "manual" && S.priceDate !== todayKey()) { priceAsked = true; $("#s-price-sub").textContent = "Updating…"; N.fuelPriceNow(); }
  });
  $("#s-priceCityFixed").addEventListener("change", (e) => {
    S.priceCityFixed = e.target.value.trim(); saveSettings("priceCityFixed");
    if (N) { priceAsked = true; $("#s-price-sub").textContent = "Updating…"; N.fuelPriceNow(); }
  });
  ["carAutoOpen", "carOnDrive", "dnd", "announce", "autoReply"].forEach((k) => $("#s-" + k).addEventListener("change", (e) => {
    S[k] = e.target.checked; saveSettings(k);
    if (k === "autoReply") $("#s-ar-row").classList.toggle("hidden", !S.autoReply);
  }));
  $("#s-autoReplyText").addEventListener("change", (e) => { S.autoReplyText = e.target.value.trim() || DEFAULTS.autoReplyText; saveSettings("autoReplyText"); });
  [["s-fuel", "fuel"], ["s-price", "price", Number], ["s-currency", "currency"], ["s-mass", "mass", Number]].forEach(([id, key, conv]) => {
    $("#" + id).addEventListener("change", (e) => { S[key] = conv ? conv(e.target.value) || DEFAULTS[key] : e.target.value || DEFAULTS[key]; saveSettings(key); });
  });
  ["home", "work"].forEach((k) => $("#s-" + k).addEventListener("change", (e) => { S[k] = e.target.value.trim(); saveSettings(k); renderNavChips(); }));
  ["autoStart", "musicOnStart", "keepScreen", "speakSummary", "slopeHint"].forEach((k) => $("#s-" + k).addEventListener("change", (e) => { S[k] = e.target.checked; saveSettings(k); }));

  // ------------------------------------------------------------------ called from Android
  window.app = {
    back() {
      if (!$("#confirm").classList.contains("hidden")) { cancelConfirm(); return true; }
      if (carOn) { if (carPanel !== "dash") { carShow("dash"); return true; } return false; }
      if (reportOpen) { closeReport(); return true; }
      if (view !== "drive") { show("drive"); return true; }
      return false;
    },
    openReport(name) { show("trips"); openReport(name); },
    onResume() {
      reloadSettings(); loadPerms(); poll(); pollMedia(); pollNav(); pollInbox(true);
      if (view === "trips" && !reportOpen) renderTrips();
      if (view === "settings") renderSettings();
      if (carOn && carPanel !== "dash") carShow(carPanel);
    },
    enterCar() { enterCar(); },
    onPip(on) {
      inPip = on;
      document.body.classList.toggle("pip", on);
      if (on) carRender();
    },
    onNative(name, payload) {
      if (name === "startFailed") { startClicked = 0; toast(payload); st.msg = payload; lastIdleHtml = ""; renderLive(); }
      else if (name === "started") { startClicked = Date.now(); }
      else if (name === "toast") toast(payload);
      else if (name === "voice") onVoice(payload);
      else if (name === "car") { if (payload === "true") { if (S.carAutoOpen) enterCar(); } else if (carOn && !isRec(st.state)) exitCar(); }
      else if (name === "perms") { loadPerms(); if (view === "settings") renderSettings(); if (carOn) carShow(carPanel); }
      else if (name === "price") {
        reloadSettings();
        if (priceAsked) toast(/^\d/.test(payload) ? `Fuel price: ${S.currency}${payload}` : payload);
        priceAsked = false;
        if (view === "settings") renderSettings();
      }
      else if (name === "imported") { toast(`Imported ${payload} file${payload === "1" ? "" : "s"}`); if (view === "trips") renderTrips(); }
      else if (name === "health") { try { renderHealth(JSON.parse(payload)); } catch (e) { renderHealth({ ok: false, error: String(e) }); } }
    },
  };

  if (!N) { $("#chip-adapter").classList.add("hidden"); $("#chip-gps").classList.add("hidden"); show("trips"); }
  renderNavChips();
  poll();
  pollMedia();
  pollNav();
  renderLive();
})();
