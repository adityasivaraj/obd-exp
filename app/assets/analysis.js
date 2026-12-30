/* Drive analysis: turns one logged drive (obd-*.csv, with or without GPS columns) into
 * distance, fuel, efficient / inefficient stretches, events and suggestions.
 *
 * Fuel model (petrol, closed loop): fuel g/s = MAF / 14.7 x (1 + (STFT1 + LTFT1) / 100) / LAMBDA_CMD.
 * The trims already include whatever the petrol needs (E20 etc.), so only the density changes with the
 * blend. Fuel cut on lift-off (STFT1 exactly 0, front O2 near 0 V, pedal released) counts as 0 g/s.
 */
(function (root) {
  "use strict";

  const FUELS = {
    E0: { density: 745, lhv: 43.4, label: "Petrol (no ethanol)" },
    E10: { density: 749, lhv: 41.7, label: "Petrol E10" },
    E20: { density: 754, lhv: 39.9, label: "Petrol E20" },
  };

  // Fuel economy a smooth driver gets in this class of car (1.5 L petrol automatic compact SUV),
  // by average moving speed. A stretch is rated against this, adjusted for climbs and stops.
  // Values are for ethanol-free petrol; refKmpl() scales them by the energy in the chosen blend.
  const REF = [[0, 5], [5, 6.3], [10, 7.5], [15, 9], [20, 10.3], [25, 11.3], [30, 12.3], [40, 13.8], [50, 14.8],
    [60, 15.3], [70, 15.3], [80, 14.8], [90, 14], [100, 13], [110, 12], [120, 10.8], [140, 8.8]];
  const E0_ENERGY = 43.4 * 745;      // MJ/kg x g/L

  const T = {
    hardAccel: 2.0,        // m/s² (0.2 g) for at least 1.5 s, or the pedal past 55 %
    hardPedal: 55,
    hardBrake: -2.5,       // m/s² for at least 1 s
    longIdle: 60,          // s standing still with the engine running
    highRpm: 3000,
    overspeed: 90,         // km/h
    cold: 70,              // °C coolant
  };

  function refKmpl(v, fuel) {
    const f = fuel ? fuel.lhv * fuel.density / E0_ENERGY : 1;
    if (!(v > 0)) return REF[0][1] * f;
    for (let i = 1; i < REF.length; i++) {
      if (v <= REF[i][0]) {
        const [v0, k0] = REF[i - 1], [v1, k1] = REF[i];
        return (k0 + (k1 - k0) * (v - v0) / (v1 - v0)) * f;
      }
    }
    return REF[REF.length - 1][1] * f;
  }

  // ------------------------------------------------------------------ CSV
  function parseCsv(text) {
    const lines = text.split(/\r?\n/).filter((l) => l.length);
    if (lines.length < 2) throw new Error("The file is empty.");
    const header = lines[0].split(",");
    const keys = header.map((h) => h.replace(/\(.*$/, "").trim());
    const n = lines.length - 1;
    const cols = {};
    keys.forEach((k) => { if (k !== "timestamp") cols[k] = new Float64Array(n).fill(NaN); });
    const stamps = [];
    for (let r = 0; r < n; r++) {
      const parts = lines[r + 1].split(",");
      for (let c = 0; c < keys.length; c++) {
        const s = parts[c];
        if (keys[c] === "timestamp") { stamps.push(s); continue; }
        if (s !== undefined && s !== "") {
          const v = +s;
          if (!isNaN(v)) cols[keys[c]][r] = v;
        }
      }
    }
    return { keys, cols, stamps, n };
  }

  function ffill(a) {
    const out = Float64Array.from(a);
    let last = NaN;
    for (let i = 0; i < out.length; i++) { if (!isNaN(out[i])) last = out[i]; else out[i] = last; }
    // back-fill the start so slow values have something from row 0
    let first = NaN;
    for (let i = 0; i < out.length; i++) if (!isNaN(out[i])) { first = out[i]; break; }
    for (let i = 0; i < out.length && isNaN(out[i]); i++) out[i] = first;
    return out;
  }

  function parseStamp(s) {
    if (!s) return null;
    const m = /^(\d{4})-(\d\d)-(\d\d)T(\d\d):(\d\d):(\d\d)(?:\.(\d+))?/.exec(s);
    if (!m) return null;
    return new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6], m[7] ? +m[7].slice(0, 3).padEnd(3, "0") : 0);
  }

  function percentile(arr, p) {
    const a = Array.from(arr).filter((x) => !isNaN(x)).sort((x, y) => x - y);
    if (!a.length) return NaN;
    return a[Math.min(a.length - 1, Math.max(0, Math.round(p / 100 * (a.length - 1))))];
  }

  function median(a) { return percentile(a, 50); }

  // ------------------------------------------------------------------ main
  function analyze(text, opts) {
    opts = Object.assign({ fuel: "E20", price: 0, mass: 1350, name: "" }, opts || {});
    const fuel = FUELS[opts.fuel] || FUELS.E20;
    const mass = +opts.mass || 1350;
    const P = parseCsv(text);
    const C = P.cols, n = P.n;
    if (!C.SPEED) throw new Error("This file has no SPEED column, so it isn't a drive log from this app or obd_logger.py.");
    if (!C.MAF) throw new Error("This log has no airflow (MAF) values, which the fuel calculation needs.");
    if (!C.t) throw new Error("This log has no time column.");

    const t = C.t;
    const get = (k, dflt) => C[k] ? ffill(C[k]) : new Float64Array(n).fill(dflt);
    if (C.MAF) C.MAF = C.MAF.map((x) => (x >= 0 && x <= 250 ? x : NaN));   // garbled replies, not readings
    const v = get("SPEED", 0), maf = get("MAF", 0), rpm = get("RPM", 800);
    const st = get("STFT1", 0), lt = get("LTFT1", 0), lam = get("LAMBDA_CMD", 1), o2 = get("O2S11", 0.5);
    const ect = get("ECT", 90), app = C.APP_D ? ffill(C.APP_D) : null, volt = get("MODULE_V", NaN);
    const fuelLevel = get("FUEL_LEVEL", NaN);
    const lat = C.LAT || null, lon = C.LON || null, alt = C.GPS_ALT || null, acc = C.GPS_ACC || null;
    const start = parseStamp(P.stamps[0]);

    // pedal released: the usual lowest reading (a few 0 readings appear while the sensor wakes up)
    const appRest = app ? percentile(Array.from(app).filter((x) => x > 1), 2) : NaN;
    // a stop = coming to a standstill after really moving (speed flickers 0-2 km/h in creeping traffic)
    const stopAt = new Uint8Array(n);
    for (let i = 0, moving = false; i < n; i++) {
      if (v[i] >= 6) moving = true;
      else if (v[i] < 1 && moving) { stopAt[i] = 1; moving = false; }
    }
    const pedal = new Float64Array(n), gs = new Float64Array(n), dt = new Float64Array(n), cut = new Uint8Array(n);
    const dist = new Float64Array(n);  // cumulative km
    for (let i = 0; i < n; i++) {
      dt[i] = i === 0 ? 0 : t[i] - t[i - 1];
      if (!(dt[i] > 0) || dt[i] > 5) dt[i] = 0;        // gap in the log: don't integrate across it
      else if (dt[i] > 2) dt[i] = 2;
      pedal[i] = app ? Math.max(0, Math.min(100, (app[i] - appRest) / (80 - appRest) * 100)) : NaN;
      const rest = !app || app[i] <= appRest + 1.5;
      cut[i] = st[i] === 0 && o2[i] < 0.12 && rest && rpm[i] > 900 && v[i] > 5 ? 1 : 0;
      const l = lam[i] > 0.5 ? lam[i] : 1;
      gs[i] = cut[i] || rpm[i] < 300 ? 0 : Math.max(0, maf[i] / 14.7 * (1 + (st[i] + lt[i]) / 100) / l);
      dist[i] = (i ? dist[i - 1] : 0) + v[i] * dt[i] / 3600;
    }

    // acceleration from speed over a ±1 s window
    const a = new Float64Array(n);
    let lo = 0, hi = 0;
    for (let i = 0; i < n; i++) {
      while (lo < i && t[i] - t[lo] > 1.0) lo++;
      if (hi < i) hi = i;
      while (hi + 1 < n && t[hi + 1] - t[i] <= 1.0) hi++;
      const span = t[hi] - t[lo];
      a[i] = span > 0.6 ? (v[hi] - v[lo]) / 3.6 / span : 0;
    }

    // speed smoothed over ~2 s (OBD speed is whole km/h and flickers), and the kinetic energy each
    // speed-up adds: the "positive kinetic energy" measure used to rate how even a drive is
    const vs = new Float64Array(n), pk = new Float64Array(n);
    for (let i = 0, j = 0, sum = 0; i < n; i++) {
      sum += v[i];
      while (t[i] - t[j] > 2) sum -= v[j++];
      vs[i] = sum / (i - j + 1) / 3.6;
      pk[i] = i && dt[i] ? Math.max(0, vs[i] * vs[i] - vs[i - 1] * vs[i - 1]) : 0;
    }

    // ---------------------------------------------------------------- events
    const events = [];
    const gpsAt = (i) => {
      if (!lat) return null;
      for (let d = 0; d < 40; d++) {
        for (const j of [i - d, i + d]) {
          if (j >= 0 && j < n && !isNaN(lat[j]) && (!acc || !(acc[j] > 40))) return [lat[j], lon[j]];
        }
      }
      return null;
    };
    const fuelBetween = (i0, i1) => { let g = 0; for (let i = i0; i <= i1; i++) g += gs[i] * dt[i]; return g; };
    const span = (cond, minDur, make) => {
      let i0 = -1;
      for (let i = 0; i <= n; i++) {
        const on = i < n && cond(i);
        if (on && i0 < 0) i0 = i;
        if (!on && i0 >= 0) {
          const i1 = i - 1;
          if (t[i1] - t[i0] >= minDur) make(i0, i1);
          i0 = -1;
        }
      }
    };
    const J_PER_G = fuel.lhv * 1000;
    span((i) => (a[i] >= T.hardAccel || (pedal[i] >= T.hardPedal && v[i] > 2)) && v[i] > 0, 1.0, (i0, i1) => {
      let amax = 0, pmax = 0;
      for (let i = i0; i <= i1; i++) { amax = Math.max(amax, a[i]); if (!isNaN(pedal[i])) pmax = Math.max(pmax, pedal[i]); }
      if (amax < T.hardAccel && t[i1] - t[i0] < 1.5) return;
      const g = fuelBetween(i0, i1);
      events.push({ type: "hardAccel", i0, i1, amax, pmax, v0: v[i0], v1: v[i1], fuelG: g, wasteG: 0.25 * g });
    });
    span((i) => a[i] <= T.hardBrake, 1.0, (i0, i1) => {
      let amin = 0;
      for (let i = i0; i <= i1; i++) amin = Math.min(amin, a[i]);
      const v0 = Math.max(v[Math.max(0, i0 - 2)], v[i0]) / 3.6, v1 = v[i1] / 3.6;
      const ke = 0.5 * mass * Math.max(0, v0 * v0 - v1 * v1);
      events.push({ type: "hardBrake", i0, i1, amin, v0: v0 * 3.6, v1: v1 * 3.6, wasteG: 0.5 * ke / (0.22 * J_PER_G) });
    });
    span((i) => v[i] < 1 && rpm[i] > 400, T.longIdle, (i0, i1) => {
      const g = fuelBetween(i0, i1), dur = t[i1] - t[i0];
      events.push({ type: "longIdle", i0, i1, dur, fuelG: g, wasteG: g * Math.max(0, dur - 30) / dur });
    });
    span((i) => rpm[i] > T.highRpm, 2, (i0, i1) => {
      let rmax = 0;
      for (let i = i0; i <= i1; i++) rmax = Math.max(rmax, rpm[i]);
      const g = fuelBetween(i0, i1);
      events.push({ type: "highRpm", i0, i1, rmax, dur: t[i1] - t[i0], fuelG: g, wasteG: 0.15 * g });
    });
    // climbing in a high gear: heavy load at low revs without much speed gain (or on a GPS-measured
    // slope of 4 %+ over 150 m). The engine then runs rich; that extra fuel is the waste counted.
    // Same rule as the live slope hint in DriveService.
    const absLoad = get("ABS_LOAD", 0), grade = new Float64Array(n).fill(NaN);
    if (alt) {
      const pts = [];
      for (let i = 0, j = 0; i < n; i++) {
        if (!isNaN(alt[i]) && (!acc || acc[i] < 15)) pts.push([dist[i], alt[i]]);
        while (pts.length > 2 && pts[1][0] < dist[i] - 0.3) pts.shift();
        const last = pts[pts.length - 1];
        if (!last || last[0] < dist[i] - 0.05) continue;
        for (const p of pts) if (p[0] <= last[0] - 0.15) grade[i] = (last[1] - p[1]) / ((last[0] - p[0]) * 1000);
      }
    }
    span((i) => ect[i] >= 70 && v[i] >= 15 && v[i] <= 90 && rpm[i] < 2100 && (absLoad[i] >= 70 || lam[i] < 0.97) &&
        (a[i] < 0.3 || (grade[i] >= 0.04 && a[i] < 0.8)), 3, (i0, i1) => {
      let vs = 0, rs = 0, rich = 0, gmax = 0;
      for (let i = i0; i <= i1; i++) {
        vs += v[i]; rs += rpm[i];
        if (lam[i] > 0.5 && lam[i] < 1) rich += gs[i] * dt[i] * (1 - lam[i]);
        if (grade[i] > gmax) gmax = grade[i];
      }
      const k = i1 - i0 + 1;
      events.push({ type: "climb", i0, i1, dur: t[i1] - t[i0], vavg: vs / k, ravg: rs / k, grade: gmax, fuelG: fuelBetween(i0, i1), wasteG: rich });
    });
    const roadLoad = (kmh) => { const s = kmh / 3.6; return 0.012 * mass * 9.81 + 0.5 * 1.2 * 0.89 * s * s; };
    span((i) => v[i] > T.overspeed, 5, (i0, i1) => {
      let vs = 0, vmax = 0;
      for (let i = i0; i <= i1; i++) { vs += v[i]; vmax = Math.max(vmax, v[i]); }
      const vavg = vs / (i1 - i0 + 1), g = fuelBetween(i0, i1);
      events.push({ type: "overspeed", i0, i1, vmax, vavg, dur: t[i1] - t[i0], fuelG: g, wasteG: g * (1 - roadLoad(85) / roadLoad(vavg)) });
    });
    events.forEach((e) => {
      e.t0 = t[e.i0]; e.t1 = t[e.i1]; e.km = dist[e.i0]; e.pos = gpsAt(e.i0);
    });
    events.sort((x, y) => x.i0 - y.i0);

    // ---------------------------------------------------------------- totals
    let fuelG = 0, idleS = 0, idleG = 0, movingS = 0, coastKm = 0, coastS = 0, coldG = 0, coldS = 0, vmax = 0, stops = 0;
    let trimSum = 0, trimN = 0, trimSum2 = 0, trimN2 = 0, voltRun = [];
    for (let i = 0; i < n; i++) {
      const g = gs[i] * dt[i];
      fuelG += g;
      stops += stopAt[i];
      if (v[i] < 1) { idleS += dt[i]; idleG += g; }
      else movingS += dt[i];
      if (cut[i]) { coastKm += v[i] * dt[i] / 3600; coastS += dt[i]; }
      if (ect[i] < T.cold) { coldG += g; coldS += dt[i]; }
      vmax = Math.max(vmax, v[i]);
      if (ect[i] >= 80 && !cut[i] && v[i] >= 40) { trimSum += st[i] + lt[i]; trimN++; }
      if (ect[i] >= 80 && !cut[i] && v[i] >= 15) { trimSum2 += st[i] + lt[i]; trimN2++; }
      if (rpm[i] > 600 && !isNaN(volt[i])) voltRun.push(volt[i]);
    }
    const km = dist[n - 1];
    const L = (g) => g / fuel.density;
    const durS = t[n - 1] - t[0];

    // ---------------------------------------------------------------- segments
    const segLen = Math.min(1.0, Math.max(0.25, km / 30));
    const bounds = [0];
    for (let i = 1; i < n; i++) if (dist[i] - dist[bounds[bounds.length - 1]] >= segLen) bounds.push(i);
    if (bounds.length > 1 && km - dist[bounds[bounds.length - 1]] < segLen / 2) bounds.pop();
    bounds.push(n - 1);
    const haveAlt = alt && Array.from(alt).some((x) => !isNaN(x));
    const altAt = (i0, i1) => {
      if (!haveAlt) return NaN;
      const vals = [];
      for (let i = i0; i <= i1; i++) if (!isNaN(alt[i]) && (!acc || acc[i] < 25)) vals.push(alt[i]);
      return vals.length ? median(vals) : NaN;
    };
    const segs = [];
    for (let s = 0; s + 1 < bounds.length; s++) {
      const i0 = bounds[s], i1 = bounds[s + 1];
      if (i1 <= i0) continue;
      let g = 0, mov = 0, idl = 0, idlG = 0, stp = 0, coast = 0, cold = 0, coldG2 = 0, ectS = 0, rmax = 0, smax = 0, pke = 0;
      for (let i = i0 + 1; i <= i1; i++) {
        g += gs[i] * dt[i];
        pke += pk[i];
        stp += stopAt[i];
        if (v[i] < 1) { idl += dt[i]; idlG += gs[i] * dt[i]; }
        else mov += dt[i];
        if (cut[i]) coast += v[i] * dt[i] / 3600;
        if (ect[i] < T.cold) { cold += dt[i]; coldG2 += gs[i] * dt[i]; }
        ectS += ect[i] * dt[i];
        rmax = Math.max(rmax, rpm[i]); smax = Math.max(smax, v[i]);
      }
      const skm = dist[i1] - dist[i0];
      const vMov = mov > 0 ? skm / (mov / 3600) : 0;
      const coords = [];
      if (lat) {
        for (let i = i0; i <= i1; i++) if (!isNaN(lat[i]) && !(acc && acc[i] > 30)) coords.push([lat[i], lon[i]]);
      }
      // climb from GPS altitude, first and last quarter of the stretch
      const q = Math.max(1, Math.floor((i1 - i0) / 4));
      const dh = altAt(i1 - q, i1) - altAt(i0, i0 + q);
      segs.push({ i0, i1, t0: t[i0], t1: t[i1], km: skm, fuelG: g, coldG: coldG2, pke, movingS: mov, idleS: idl, idleG: idlG, stops: stp,
        vMov, vAvg: (t[i1] - t[i0]) > 0 ? skm / ((t[i1] - t[i0]) / 3600) : 0, vmax: smax, coastKm: coast,
        coldFrac: (t[i1] - t[i0]) > 0 ? cold / (t[i1] - t[i0]) : 0, ect: ectS / Math.max(1e-6, t[i1] - t[i0]), rmax,
        dh: isNaN(dh) || Math.abs(dh) < 3 ? 0 : dh, coords });
    }
    // connect the polylines so the map has no gaps between stretches
    for (let s = 1; s < segs.length; s++) {
      const p = segs[s - 1].coords;
      if (p.length && segs[s].coords.length) segs[s].coords.unshift(p[p.length - 1]);
    }

    // expected fuel for each stretch and rating
    for (const sg of segs) {
      const shortIdleG = Math.min(sg.idleG, 0.12 * Math.min(sg.idleS, 45 * Math.max(1, sg.stops)));
      let expG = sg.km / refKmpl(sg.vMov, fuel) * fuel.density + shortIdleG;
      expG += 0.25 * sg.coldG;       // a cold engine needs extra fuel whoever drives
      const climbG = mass * 9.81 * sg.dh / (0.25 * J_PER_G);
      expG = Math.max(expG * 0.35, expG + (sg.dh > 0 ? climbG : 0.6 * climbG));
      sg.expG = expG;
      // speeding up beyond one pull-away per stop and gentle traffic flow (0.3 m/s²): about 60 % of
      // that energy is braked away instead of being used
      const allow = 0.3 * sg.km * 1000 + sg.stops * Math.pow(sg.vMov / 3.6, 2);
      sg.pkeRate = sg.km > 0.05 ? sg.pke / (sg.km * 1000) : 0;
      sg.unevenG = sg.pkeRate > 0.45 ? 0.6 * 0.5 * mass * Math.max(0, sg.pke - allow) / (0.22 * J_PER_G) : 0;
      sg.kmpl = sg.fuelG > 0.5 ? sg.km / L(sg.fuelG) : null;
      sg.ref = refKmpl(sg.vMov, fuel);
      sg.ratio = sg.fuelG > 0.5 ? expG / sg.fuelG : 1.2;
      sg.events = events.filter((e) => e.i0 >= sg.i0 && e.i0 < sg.i1);
      sg.rating = sg.km < 0.05 && sg.idleS > 30 ? "poor" : sg.ratio >= 0.95 ? "good" : sg.ratio >= 0.75 ? "fair" : "poor";
    }

    // ---------------------------------------------------------------- stretches = runs of same rating
    const stretches = [];
    for (let s = 0; s < segs.length; s++) {
      const last = stretches[stretches.length - 1];
      if (last && last.rating === segs[s].rating) last.segs.push(s);
      else stretches.push({ rating: segs[s].rating, segs: [s] });
    }
    stretches.forEach((sr, idx) => {
      const ss = sr.segs.map((k) => segs[k]);
      const sum = (f) => ss.reduce((acc2, x) => acc2 + f(x), 0);
      sr.id = idx + 1;
      sr.i0 = ss[0].i0; sr.i1 = ss[ss.length - 1].i1; sr.t0 = t[sr.i0]; sr.t1 = t[sr.i1];
      sr.km0 = dist[sr.i0]; sr.km = sum((x) => x.km); sr.fuelG = sum((x) => x.fuelG); sr.expG = sum((x) => x.expG);
      sr.idleS = sum((x) => x.idleS); sr.stops = sum((x) => x.stops); sr.coastKm = sum((x) => x.coastKm);
      sr.movingS = sum((x) => x.movingS);
      sr.unevenG = sum((x) => x.unevenG); sr.pkeRate = sr.km > 0.05 ? sum((x) => x.pke) / (sr.km * 1000) : 0;
      sr.vMov = sr.movingS > 0 ? sr.km / (sr.movingS / 3600) : 0;
      sr.vmax = Math.max(...ss.map((x) => x.vmax));
      sr.dh = sum((x) => x.dh);
      sr.coldFrac = sum((x) => x.coldFrac * (x.t1 - x.t0)) / Math.max(1e-6, sr.t1 - sr.t0);
      sr.ect = sum((x) => x.ect * (x.t1 - x.t0)) / Math.max(1e-6, sr.t1 - sr.t0);
      sr.kmpl = sr.fuelG > 0.5 ? sr.km / L(sr.fuelG) : null;
      sr.ref = refKmpl(sr.vMov, fuel);
      sr.ratio = sr.fuelG > 0.5 ? sr.expG / sr.fuelG : 1.2;
      sr.extraG = Math.max(0, sr.fuelG - sr.expG);
      sr.events = events.filter((e) => e.i0 >= sr.i0 && e.i0 < sr.i1);
      sr.pos = gpsAt(sr.i0);
      sr.causes = causesFor(sr, fuel);
      sr.good = sr.rating === "good" ? goodPoints(sr) : [];
    });

    // ---------------------------------------------------------------- suggestions for the whole drive
    const byType = (ty) => events.filter((e) => e.type === ty);
    const wasteOf = (ty) => byType(ty).reduce((s, e) => s + (e.wasteG || 0), 0);
    const tips = [];
    const ml = (g) => L(g) * 1000;
    const price = +opts.price || 0;
    const push = (key, title, text, wasteG) => tips.push({ key, title, text, wasteMl: ml(wasteG), cost: L(wasteG) * price });
    const li = byType("longIdle");
    if (li.length) {
      const dur = li.reduce((s, e) => s + e.dur, 0);
      push("longIdle", "Switch off at long stops",
        `You stood still with the engine running for over a minute ${li.length} time${li.length > 1 ? "s" : ""} (${fmtDur(dur)} in total). ` +
        `Idling burns about ${(L(idleG) / Math.max(1e-6, idleS / 3600)).toFixed(1)} L/h while going nowhere. For stops you expect to last ` +
        "more than a minute (level crossings, long signals, waiting for someone), switch the engine off.", wasteOf("longIdle"));
    }
    const ha = byType("hardAccel");
    if (ha.length) {
      const worst = ha.reduce((m, e) => (e.amax > m.amax ? e : m), ha[0]);
      push("hardAccel", "Pull away more gently",
        `${ha.length} hard acceleration${ha.length > 1 ? "s" : ""}` + (worst.amax > 0 ? ` (hardest ${(worst.amax / 9.81).toFixed(2)} g, ${Math.round(worst.v0)}→${Math.round(worst.v1)} km/h)` : "") +
        ". Press the pedal about a third of the way and take roughly 8–10 s to reach 40 km/h. The gearbox shifts up sooner and the " +
        "engine stays at low revs, where it is most efficient.", wasteOf("hardAccel"));
    }
    const cl = byType("climb");
    if (cl.length) {
      const dur = cl.reduce((s, e) => s + e.dur, 0), r = cl.reduce((s, e) => s + e.ravg * e.dur, 0) / Math.max(1e-6, dur);
      push("climb", "Shift down for climbs",
        `You climbed in a high gear ${cl.length} time${cl.length > 1 ? "s" : ""} (${fmtDur(dur)} in total, at about ${Math.round(r)} rpm). ` +
        "With a heavy pedal at low revs the engine runs rich, and the gearbox downshifts late. At the start of a climb move the " +
        "lever to S, or give one firm press of the pedal so it shifts down early, then ease off; back to D at the top. Slowly " +
        "pressing deeper and deeper keeps it in the high gear.", wasteOf("climb"));
    }
    const hb = byType("hardBrake");
    if (hb.length) {
      push("hardBrake", "Lift off earlier instead of braking hard",
        `${hb.length} hard stop${hb.length > 1 ? "s" : ""}. Braking hard throws away the momentum you paid fuel for. Look further ahead ` +
        "and lift off the pedal early: above about 20 km/h the engine then cuts fuel completely" +
        (coastKm > 0.05 ? ` (you already coasted ${coastKm.toFixed(1)} km on zero fuel this drive)` : "") + ".", wasteOf("hardBrake"));
    }
    const unevenG = segs.reduce((s2, x) => s2 + x.unevenG, 0);
    if (unevenG > 1) {
      const unevenKm = segs.filter((x) => x.unevenG > 0).reduce((s2, x) => s2 + x.km, 0);
      push("uneven", "Keep a steady speed",
        `On ${unevenKm.toFixed(1)} km you sped up and slowed down again and again. Every speed-up you later brake away costs fuel. ` +
        "Leave a bigger gap to the car ahead and hold the pedal still; small speed changes can be done by lifting off, which costs nothing.", unevenG);
    }
    const hr = byType("highRpm");
    if (hr.length) {
      push("highRpm", "Keep the revs down",
        `The engine ran above ${T.highRpm} rpm for ${fmtDur(hr.reduce((s, e) => s + e.dur, 0))}. A lighter foot lets the automatic gearbox ` +
        "change up; around 1,500–2,500 rpm is this engine's efficient range.", wasteOf("highRpm"));
    }
    const os = byType("overspeed");
    if (os.length) {
      push("overspeed", "Cruise a little slower",
        `${fmtDur(os.reduce((s, e) => s + e.dur, 0))} above ${T.overspeed} km/h (top ${Math.round(vmax)} km/h). Air drag grows with the square ` +
        "of speed: cruising at 80–90 km/h instead of 100–110 uses roughly 15–25% less fuel per km.", wasteOf("overspeed"));
    }
    if (coldS > 0.3 * durS && durS > 120) {
      push("cold", "Short trips on a cold engine",
        `The engine was below ${T.cold} °C for ${fmtDur(coldS)} of this ${fmtDur(durS)} drive, when it needs extra fuel. Combining ` +
        "errands into one trip helps. Drive off gently rather than idling to warm up: it warms faster under light load.", 0.2 * coldG);
    }
    const stopsPerKm = km > 0.2 ? stops / km : 0;
    if (stopsPerKm > 1.5 && km > 1) {
      push("stopGo", "Stop-and-go traffic",
        `${stops} stops in ${km.toFixed(1)} km. Each stop-and-pull-away costs fuel no matter how you drive. If this is a regular trip, ` +
        "another route or time with fewer signals and less traffic would save the most.", 0);
    }
    tips.sort((x, y) => y.wasteMl - x.wasteMl);

    // ---------------------------------------------------------------- engine notes
    const notes = [];
    const trimWarm = trimN > 20 ? trimSum / trimN : trimN2 > 20 ? trimSum2 / trimN2 : NaN;
    if (trimWarm > 8) {
      notes.push({ level: "warn", text: `The engine computer added ${trimWarm.toFixed(1)}% fuel on average while cruising warm (normal is within ±5%). ` +
        "E20 petrol explains part of it; a dirty airflow (MAF) sensor or low fuel pressure the rest. See FINDINGS F1–F3." });
    } else if (trimWarm < -8) {
      notes.push({ level: "warn", text: `The engine computer removed ${(-trimWarm).toFixed(1)}% fuel on average while cruising warm. Worth checking.` });
    } else if (!isNaN(trimWarm)) {
      notes.push({ level: "ok", text: `Fuel trim while cruising warm: ${trimWarm >= 0 ? "+" : ""}${trimWarm.toFixed(1)}% (normal).` });
    }
    const vrun = median(voltRun);
    if (!isNaN(vrun)) {
      notes.push(vrun < 13.0 ? { level: "warn", text: `Battery voltage with the engine running was only ${vrun.toFixed(1)} V (13.5–14.7 V means it's charging).` }
        : { level: "ok", text: `Charging voltage ${vrun.toFixed(1)} V (normal).` });
    }
    const ectMax = Math.max(...Array.from(ect).filter((x) => !isNaN(x)));
    if (ectMax > 108) notes.push({ level: "warn", text: `Coolant reached ${Math.round(ectMax)} °C. Keep an eye on the temperature gauge.` });

    // ---------------------------------------------------------------- score
    const expTotal = segs.reduce((s, x) => s + x.expG, 0);
    const ratio = fuelG > 1 ? expTotal / fuelG : 1;
    const harshPer10 = km > 0.5 ? (ha.length + hb.length) / km * 10 : 0;
    const score = Math.max(0, Math.min(100, Math.round(40 + 60 * (ratio - 0.6) / 0.5 - Math.min(20, 3 * harshPer10))));

    // ---------------------------------------------------------------- chart series (downsampled)
    const step = Math.max(1, Math.floor(n / 700));
    const series = { t: [], v: [], kmpl: [], rpm: [], lph: [] };
    let accD = 0, accF = 0;
    for (let i = 0; i < n; i++) {
      accD = accD * Math.max(0, 1 - dt[i] / 5) + v[i] * dt[i] / 3600;
      accF = accF * Math.max(0, 1 - dt[i] / 5) + L(gs[i] * dt[i]);
      if (i % step) continue;
      series.t.push(t[i]); series.v.push(v[i]); series.rpm.push(rpm[i]);
      series.lph.push(L(gs[i]) * 3600);
      series.kmpl.push(v[i] > 3 ? Math.min(40, accF > 1e-7 ? accD / accF : 40) : null);
    }
    const segOfT = segs.map((s) => [s.t0, s.t1, s.rating]);

    const fuelStart = percentile(Array.from(fuelLevel).slice(0, 30), 50), fuelEnd = percentile(Array.from(fuelLevel).slice(-30), 50);
    return {
      name: opts.name, start: start ? start.getTime() : null, durS, movingS, idleS, rows: n, hasGps: !!(lat && segs.some((s) => s.coords.length)),
      km, fuelL: L(fuelG), kmpl: fuelG > 1 ? km / L(fuelG) : null, l100: km > 0.05 ? L(fuelG) / km * 100 : null,
      cost: L(fuelG) * price, avgSpeed: durS > 0 ? km / (durS / 3600) : 0, movingSpeed: movingS > 0 ? km / (movingS / 3600) : 0,
      vmax, idleL: L(idleG), coastKm, coastS, stops, ratio, score, expectedKmpl: expTotal > 1 ? km / L(expTotal) : null,
      trimWarm, fuelLevelStart: fuelStart, fuelLevelEnd: fuelEnd, ectMax,
      fuelType: opts.fuel, fuelLabel: fuel.label, price,
      segments: segs, stretches, events, tips, notes, series, segOfT,
      counts: { hardAccel: ha.length, hardBrake: hb.length, longIdle: li.length, highRpm: hr.length, overspeed: os.length, climb: cl.length },
    };
  }

  // why a stretch used more (or less) than expected
  function causesFor(sr, fuel) {
    const out = [];
    const ml = (g) => g / fuel.density * 1000;
    const ev = (ty) => sr.events.filter((e) => e.type === ty);
    const li = ev("longIdle"), ha = ev("hardAccel"), hb = ev("hardBrake"), hr = ev("highRpm"), os = ev("overspeed");
    if (li.length) out.push({ key: "longIdle", ml: ml(li.reduce((s, e) => s + e.wasteG, 0)),
      text: `Engine idling while stopped for ${fmtDur(li.reduce((s, e) => s + e.dur, 0))}`,
      tip: "Switch the engine off for stops longer than a minute." });
    if (ha.length) out.push({ key: "hardAccel", ml: ml(ha.reduce((s, e) => s + e.wasteG, 0)),
      text: `${ha.length} hard acceleration${ha.length > 1 ? "s" : ""}`,
      tip: "Accelerate gently: about a third of the pedal, 8–10 s to 40 km/h." });
    if (hb.length) out.push({ key: "hardBrake", ml: ml(hb.reduce((s, e) => s + e.wasteG, 0)),
      text: `${hb.length} hard stop${hb.length > 1 ? "s" : ""} (from ${Math.round(Math.max(...hb.map((e) => e.v0)))} km/h)`,
      tip: "Lift off earlier and let the car coast on zero fuel before braking." });
    const cl = ev("climb");
    if (cl.length) out.push({ key: "climb", ml: ml(cl.reduce((s, e) => s + e.wasteG, 0)),
      text: `Climbing in a high gear for ${fmtDur(cl.reduce((s, e) => s + e.dur, 0))}`,
      tip: "Move the lever to S at the start of a climb, or press firmly once so it shifts down." });
    if (hr.length) out.push({ key: "highRpm", ml: ml(hr.reduce((s, e) => s + e.wasteG, 0)),
      text: `High revs (up to ${Math.round(Math.max(...hr.map((e) => e.rmax)))} rpm)`,
      tip: "Ease off the pedal so the gearbox upshifts; stay under 2,500 rpm." });
    if (sr.unevenG > 0.5) out.push({ key: "uneven", ml: ml(sr.unevenG),
      text: "Uneven speed: speeding up and slowing down again and again",
      tip: "Hold a steady speed and leave a bigger gap, so you can lift off instead of braking." });
    if (os.length) out.push({ key: "overspeed", ml: ml(os.reduce((s, e) => s + e.wasteG, 0)),
      text: `Fast cruising (up to ${Math.round(Math.max(...os.map((e) => e.vmax)))} km/h)`,
      tip: "Cruise at 80–90 km/h: air drag rises steeply above that." });
    out.sort((x, y) => y.ml - x.ml);
    // conditions the driver mostly can't change
    if (sr.km > 0.1 && sr.stops / sr.km > 2) out.push({ key: "stopGo", ml: 0, text: `Stop-and-go: ${sr.stops} stops in ${sr.km.toFixed(1)} km`,
      tip: "Leave a bigger gap and roll gently instead of stop-start; a different route or time may avoid it." });
    else if (sr.vMov > 0 && sr.vMov < 15 && sr.km > 0.1) out.push({ key: "crawl", ml: 0, text: `Slow traffic (moving average ${Math.round(sr.vMov)} km/h)`,
      tip: "Crawling traffic is inefficient for any car; if it's a regular trip, try another time or route." });
    if (sr.dh > 4) out.push({ key: "uphill", ml: 0, text: `Uphill, about +${Math.round(sr.dh)} m`, tip: "Climbs cost fuel; this part isn't a driving fault." });
    if (sr.coldFrac > 0.5) out.push({ key: "cold", ml: 0, text: `Engine still warming up (coolant ~${Math.round(sr.ect)} °C)`,
      tip: "A cold engine needs extra fuel; drive off gently rather than idling to warm up." });
    if (!out.length && sr.rating !== "good") out.push({ key: "other", ml: 0, text: "No clear driving cause: traffic, A/C load or a slight incline",
      tip: "Nothing to change in your driving here; the A/C alone can add 0.5–1 L/h." });
    return out;
  }

  function goodPoints(sr) {
    const pts = [];
    if (sr.coastKm > 0.05) pts.push(`coasted ${sr.coastKm.toFixed(2)} km on zero fuel`);
    if (!sr.events.some((e) => e.type === "hardAccel" || e.type === "hardBrake")) pts.push("smooth, no harsh acceleration or braking");
    if (sr.vMov >= 35 && sr.vMov <= 85) pts.push(`steady ${Math.round(sr.vMov)} km/h average`);
    if (sr.dh < -4) pts.push(`downhill ${Math.round(-sr.dh)} m helped`);
    return pts;
  }

  function fmtDur(s) {
    s = Math.round(s);
    if (s < 60) return `${s} s`;
    const m = Math.floor(s / 60), r = s % 60;
    if (m < 60) return r ? `${m} min ${r} s` : `${m} min`;
    return `${Math.floor(m / 60)} h ${m % 60} min`;
  }

  const api = { analyze, parseCsv, refKmpl, fmtDur, FUELS, T };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.DriveAnalysis = api;
})(this);
