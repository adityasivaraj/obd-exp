# Findings

What the logs have shown about the car so far: 2016 Ford EcoSport, 4-cylinder petrol, dual-clutch
automatic. Add new findings at the bottom of the list. Don't delete old ones: change the status and add
a dated line under **History**, so it's clear what changed and why.

**Status:** **Confirmed** = shown directly by the data · **Likely** = best explanation so far, not
proven · **Open** = still to check · **Ruled out** = the data contradicts it.

"Total trim" below is LTFT1 + STFT1: how much fuel the engine computer adds (+) or removes (−)
compared with its base map. "Warm" means coolant at 80 °C or more (85 °C in the airflow table).

## Summary

| # | Finding | Status | Since |
|---|---|---|---|
| F1 | Engine computer adds about 11–13% fuel, in every drive | Confirmed | 2026-12-20 |
| F2 | The extra fuel is the same at all airflows, so a vacuum leak is unlikely | Likely | 2026-12-27 |
| F3 | E20 petrol may explain most of F1 | Open | 2026-12-27 |
| F4 | Catalyst is working | Likely | 2026-12-27 |
| F5 | Catalyst and O2 sensor self-tests haven't finished in ~1,700 km | Confirmed | 2026-12-27 |
| F6 | Permanent code P0010 (intake cam timing actuator circuit), check-engine light off | Confirmed | 2026-12-27 |
| F7 | No misfires on any cylinder | Confirmed | 2026-12-27 |
| F8 | Battery rests at about 12.2 V, a bit low | Open | 2026-12-27 |
| F9 | Gearbox clutches open in Park, no clutch faults | Confirmed | 2026-12-20 |
| F10 | Gearbox ID scan not done yet | Open | 2026-12-27 |
| F11 | The phone logs about 1.8× faster than the PC | Confirmed | 2026-12-27 |
| F12 | Warm idle trim higher after short cold drives (20–26%) | Open | 2026-12-28 |
| F13 | USB-C hub works: data and charging together; short 3.7 s logging gaps | Open | 2026-12-28 |

## Details

### F1. Engine computer adds about 11–13% fuel (Confirmed)
- Warm cruise (≥ 40 km/h): LTFT1 12.5–13.9% in every drive from Dec 22 to Dec 28; total trim 12.6–15.8%.
- Warm idle varies more: total trim 5.8–14.9%.
- FORScan on Dec 20 (hot idle only): LTFT1 7.3%, STFT1 −1.3%.
- Stable: not getting worse. No fault code for it.
- Evidence: all `logs/obd-*.csv`, `logs/pcm-20122026-1735.csv`.

### F2. Extra fuel is the same at all airflows (Likely)
Total trim across all warm logs, grouped by airflow (MAF):

| MAF (g/s) | 0–2 | 2–4 | 4–6 | 6–8 | 8–10 | 10–12 | 12–14 | 14–16 | 16+ |
|---|---|---|---|---|---|---|---|---|---|
| Mean total trim | 14.0% | 11.3% | 10.6% | 11.7% | 12.3% | 12.1% | 10.6% | 11.4% | 10.9% |

A vacuum leak lets in a fixed amount of unmeasured air, so its trim is highest at idle and shrinks as
airflow rises. Here it stays at about +11–12% from idle to hard acceleration. That points to something
proportional to all fuel or air instead:
- the fuel itself (F3)
- the airflow sensor reading low (dirty MAF)
- low fuel pressure or partly blocked injectors

The slightly higher value below 2 g/s could be a very small leak, but it isn't the main cause.

### F3. E20 petrol may explain most of F1 (Open)
- Petrol with 20% ethanol needs about 7–8% more fuel for the same air than ethanol-free petrol.
- A 2016 car isn't calibrated for E20, so the engine computer covers the difference with fuel trim.
  That alone would account for most of F1, leaving +3–5%, which is normal.
- The tank was refilled around Dec 20–21: fuel 98% on Dec 21. FORScan's Dec 20 idle trim (+6%) was
  lower than later idle trims, but conditions differed, so this is only a hint.
- To check: note the fuel type at each fill. If one fill without ethanol, or with less, is possible,
  log a drive after it. Trim dropping by several % would confirm it.
- Retuning for E20 isn't needed while trim stays well below the point where the engine computer sets a
  lean code (typically around +25% total). The trim already corrects the mixture, and a remap
  wouldn't recover the mileage E20 costs. Worth more: ask at the next service whether the fuel hoses
  and seals are E20-compatible.

### F4. Catalyst is working (Likely)
- Steady warm driving: the front O2 sensor switches 35–76 times a minute, so it's responsive.
- The rear O2 sensor stays fairly steady at about 0.5–0.6 V. It crosses the midpoint only 4–13% as
  often as the front one.
- A worn catalyst lets the rear sensor copy the front one.
- Not yet confirmed by the car itself, because the catalyst self-test hasn't finished (F5).

### F5. Catalyst and O2 sensor self-tests haven't finished (Confirmed)
- `info` Dec 27: Catalyst and O2 sensor monitors NOT complete. Misfire, fuel system and components
  are complete.
- Distance since codes were last cleared (DIST_CLR): 1,602 km on Dec 21, 1,705 km on Dec 27.
- The mode06 catalyst and O2 results are all 0: those tests haven't produced a result yet.
- Likely cause: the drives are short and slow. Top speed was 67 km/h, with at most about 4 minutes
  per drive above 40 km/h. These tests need several minutes of steady cruising.
- Next: one drive with at least 10 minutes steady at 60–90 km/h, then idle 1 minute, then `info` and
  `mode06`.

### F6. Permanent code P0010, check-engine light off (Confirmed)
- `info` Dec 27, both reports: permanent P0010, no stored or pending codes, light off.
- P0010 = intake camshaft timing (VVT) actuator circuit, bank 1. The fault was set at some point in
  the past.
- A permanent code stays until the engine computer re-tests that system and it passes; clearing
  codes doesn't remove it.
- mode06 MID 35 (VVT monitor, bank 1) has no result yet: value 0 with an invalid range. Reports before
  Dec 27's fix printed this as FAIL.
- Next: the steady drive from F5 should let it re-test. If P0010 comes back as pending or stored,
  check the cam timing solenoid connector and wiring.

### F7. No misfires (Confirmed)
- mode06 Dec 27 (two reports): misfire counts 0 on cylinders 1–4 and overall.
- `info`: the misfire monitor is complete.

### F8. Battery rests at about 12.2 V (Open)
- Engine off before starting: 12.2 V on Dec 22 (morning) and on Dec 27 (after about 30 minutes
  parked). A healthy, fully charged battery rests at about 12.6 V.
- Cranking dips to 11.7–11.9 V, and charging is 13.6–14.4 V with the engine running. Both are fine.
- Next: run `info` after the car has stood overnight, before starting. Below about 12.4 V, have the
  battery tested; short trips may not be recharging it.

### F9. Gearbox clutches open in Park, no clutch faults (Confirmed)
- FORScan Dec 20, warm idle in Park: CLTC_A and CLTC_B slip both equal engine RPM (763–829 rpm).
  That means both clutches are fully open, as they should be.
- All clutch fault flags read "No Fault".
- Evidence: `logs/tcm-20122026-1740.csv`.

### F10. Gearbox ID scan not done yet (Open)
- The Dec 27 `scan --ecu 7E1` ran for about 20 seconds and found nothing. It was stopped long before
  the end.
- The full range takes roughly 2 hours. Run it in Park in chunks:
  `--start 0000 --end 0FFF`, then `1000`–`1FFF`, and so on.
- Needed before gearbox clutch values can be logged with `log`.

### F11. The phone logs about 1.8× faster than the PC (Confirmed)
- Same values logged: 4.7–4.9 rows a second on the phone over USB, 2.6–2.7 on the PC.
- The adapter is a vLinker FS (USB 0403:6015, ELM327 v2.3) at 115200 baud.

### F12. Warm idle trim higher after short cold drives (Open)
- Total trim at warm idle (MAF under 4 g/s): 25.7% on the Dec 28 morning drive (38 readings) and
  19.6% that evening (65 readings), against 12.9% on Dec 27 and 5.8–14.9% before.
- Both drives started cold (27 °C and 36 °C coolant) and were short, so there were few warm idle
  readings, all soon after warm-up. Warm cruise trim stayed normal (F1), so this is idle only.
- Single LTFT1 spikes to 38–44% appear in both logs (64.8% on Dec 27). They are one-reading glitches,
  not real changes.
- A higher idle trim is what a small vacuum leak would show (F2). Watch it: if warm idle trim stays
  above about 20% on a longer drive, check the intake hoses and the PCV valve.
- Evidence: `logs/obd-20261228-094428.csv`, `logs/obd-20261228-191058.csv`.

### F13. USB-C hub works, with short logging gaps (Open)
- Hub: Insignia NS-PU378CHM (USB-C PD in, USB-A to the vLinker). Both Dec 28 drives recorded the
  whole way with no reconnects, at about 4.4 rows a second (median 0.21 s between rows).
- New: gaps of 3.7–3.9 s with no rows: 4 in the morning drive (one of 8.8 s at t=239 s) and 8 in the
  evening. The Dec 27 drives without the hub had none. Rows after a gap are sometimes incomplete.
- Not yet known whether the adapter or car stopped answering, or the hub delayed USB traffic. From
  version 1.0.261228.2101, each drive also writes `obd-<time>-events.txt` next to the CSV, with what
  the adapter answered at each gap and any USB drop-outs. Check it after the next drive.
- The gaps lose about 1% of the readings, so the analysis isn't affected.

## Drives

| Log | Device | Distance | Time | Coolant | Warm cruise LTFT / total | Notes |
|---|---|---|---|---|---|---|
| `pcm-20122026-1735` / `tcm-…-1740` | PC, FORScan | 0 km | 9 min | 83–100 °C | (idle only) LTFT 7.3 / total ~6.0% | Park, warm |
| `obd-20261221-094902` | PC | 1.6 km | 6 min | 26→77 °C | (never warm) | cold start |
| `obd-20261222-094136` | PC | 1.6 km | 6 min | 27→77 °C | (never warm) | cold start |
| `obd-20261222-190254` | PC | 2.7 km | 10 min | 43→93 °C | 13.9 / 15.8% | |
| `obd-20261223-095640` | PC | 1.6 km | 8 min | 27→82 °C | (no cruise) | cold start |
| `obd-20261225-190005` | PC | 30.9 km | 130 min | 30→100 °C | 13.5 / 13.2% | long city drive |
| `obd-20261225-224307` | PC | 8.4 km | 31 min | 63→96 °C | 13.3 / 14.1% | |
| `obd-20261227-142114` | Phone | 3.0 km | 7 min | 61→91 °C | 12.6 / 12.6% | first phone log |
| `obd-20261227-145535` | Phone | 4.2 km | 10 min | 72→98 °C | 12.7 / 13.4% | |
| `obd-20261227-150838` | Phone | 0.7 km | 3 min | 96→99 °C | (no cruise) | |
| `obd-20261228-094428` | Phone, hub | 1.6 km | 7 min | 27→81 °C | (no cruise) | cold start; 6.5 km/L |
| `obd-20261228-191058` | Phone, hub | 2.7 km | 8 min | 36→90 °C | 12.5 / 14.6% | 9.5 km/L |

## History
- 2026-12-27: File started. F1, F9 from the Dec 20–25 logs; the rest from the first phone drives
  (Dec 27). The mode06 report now labels untested rows "not run" or "no range" instead of PASS/FAIL.
- 2026-12-28: Added the two Dec 28 phone drives (first with the USB-C hub). F1 range widened to
  12.5% (still stable). New F12 (warm idle trim after short cold drives) and F13 (hub works; short
  logging gaps, event log added to find out why).
