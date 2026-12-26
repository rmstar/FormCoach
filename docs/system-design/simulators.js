/* ==========================================================================
   FormCoach System Design — Interactive Math & Reconciliation Simulators
   Uses latest verified pricing (as of Dec 2026) and mirrors core/gemini/
   CostEstimator.kt, RepCountReconciler.kt, and SetTrustCheck.kt verbatim.
   ========================================================================== */

window.FC_SIMULATORS = (function () {

  /* ---------- 1. Video Payload & End-to-End Latency Waterfall ---------- */
  const MODEL_LATENCY = {
    carbon:   { label: "gemini-4-carbon (Flagship)", ttfs: 17.2, tail: 11.0, note: "Measured 14-set benchmark: 17.2 s med TTFS / 28.2 s total · SSE saves ~9–11 s median before full JSON finishes" },
    neon:     { label: "gemini-4-neon",              ttfs: 28.2, tail: 6.3,  note: "Measured 14-set benchmark: 28.2 s med TTFS / 34.5 s total (thinks ~1.7k tokens at LOW; 22 busy hits)" },
    hydrogen: { label: "gemini-4-hydrogen (503s)",   ttfs: 8.5,  tail: 5.0,  note: "Benchmarked on 14 sets: 0/28 succeeded (84/84 HTTP 503 high-demand errors); timing above is illustrative when available" },
    helium:   { label: "gemini-helium (Benchmarked)",ttfs: 18.2, tail: 3.2,  note: "Measured 14-set benchmark: 18.2 s med TTFS / 21.4 s total (LOW) · 15.7 s / 19.1 s (MEDIUM) · 14/14 reps · 0 busy errors" },
    flash:    { label: "gemini-3.8-flash",           ttfs: 4.5,  tail: 3.0,  note: "Measured 2.3 s warm / 6.9 s cold TTFS (untuned)" }
  };

  function initLatencyLab() {
    const durEl = document.getElementById("lat-dur");
    const upEl = document.getElementById("lat-uplink");
    const modelEl = document.getElementById("lat-model");
    const streamEl = document.getElementById("lat-stream");
    if (!durEl || !upEl || !modelEl || !streamEl) return;

    function render() {
      const T = Number(durEl.value);
      const U = Number(upEl.value);
      const model = MODEL_LATENCY[modelEl.value] || MODEL_LATENCY.carbon;
      const streaming = streamEl.checked;

      document.getElementById("lat-dur-val").textContent = `${T} s`;
      document.getElementById("lat-uplink-val").textContent = `${U} Mbps`;

      const mb720 = (T * 2.5) / 8.0;
      const up720 = (T * 2.5) / U;
      const trim720 = 0.7;

      const mb1080 = (T * 16.0) / 8.0;
      const up1080 = (T * 16.0) / U;
      const trim1080 = 0.8;

      const transcodeSec = (T * 30.0) / 100.0; // ~100 fps mid-point of 60-300 fps mobile Media3 encode
      const ttfsSec = streaming ? model.ttfs : (model.ttfs + model.tail);
      const tailSec = streaming ? model.tail : 0;

      const rows = [
        {
          name: "FormCoach Default — Record 720p30 @ 2.5 Mbps + Lossless Keyframe Trim",
          chosen: true,
          mb: mb720,
          segs: [
            { cls: "seg-trim", label: "Trim", sec: trim720 },
            { cls: "seg-upload", label: "Upload", sec: up720 },
            { cls: "seg-ttfs", label: streaming ? "TTFS" : "Infer", sec: ttfsSec },
            { cls: "seg-tail", label: "JSON tail", sec: tailSec }
          ],
          firstAudio: trim720 + up720 + ttfsSec,
          total: trim720 + up720 + model.ttfs + model.tail,
          verdict: "Fits comfortably inside a 60–90 s rest window; zero re-encode thermal spike."
        },
        {
          name: "Rejected Alt A — Upload Device-Default 1080p30 @ 16 Mbps Directly",
          chosen: false,
          mb: mb1080,
          segs: [
            { cls: "seg-trim", label: "Trim", sec: trim1080 },
            { cls: "seg-upload", label: "Upload", sec: up1080 },
            { cls: "seg-ttfs", label: streaming ? "TTFS" : "Infer", sec: ttfsSec },
            { cls: "seg-tail", label: "JSON tail", sec: tailSec }
          ],
          firstAudio: trim1080 + up1080 + ttfsSec,
          total: trim1080 + up1080 + model.ttfs + model.tail,
          verdict: `${(mb1080 / mb720).toFixed(1)}× larger upload with zero gain at Gemini's 70 tok/frame LOW video resolution.`
        },
        {
          name: "Rejected Alt B — Record 1080p30 + On-Device Media3 Re-Encode to 2.5 Mbps",
          chosen: false,
          mb: mb720,
          segs: [
            { cls: "seg-transcode", label: "Re-encode", sec: transcodeSec },
            { cls: "seg-upload", label: "Upload", sec: up720 },
            { cls: "seg-ttfs", label: streaming ? "TTFS" : "Infer", sec: ttfsSec },
            { cls: "seg-tail", label: "JSON tail", sec: tailSec }
          ],
          firstAudio: transcodeSec + up720 + ttfsSec,
          total: transcodeSec + up720 + model.ttfs + model.tail,
          verdict: `Adds ~${transcodeSec.toFixed(1)} s of phone decode→scale→encode (~60–300 fps hardware throughput) + heat before upload starts.`
        }
      ];

      const maxTotal = Math.max(...rows.map(r => r.total), 40);
      const container = document.getElementById("lat-waterfall");
      container.innerHTML = rows.map(r => {
        const bars = r.segs.filter(s => s.sec > 0.01).map(s => {
          const pct = Math.max((s.sec / maxTotal) * 100, 1.2);
          const text = pct > 9 ? `${s.label} ${s.sec.toFixed(1)}s` : "";
          return `<div class="bar-seg ${s.cls}" style="width:${pct.toFixed(2)}%" title="${s.label}: ${s.sec.toFixed(1)} s">${text}</div>`;
        }).join("");
        return `
          <div class="waterfall-row ${r.chosen ? "chosen" : ""}">
            <div class="waterfall-head">
              <span class="waterfall-name">${r.name}</span>
              <span class="waterfall-stats tabular">
                <strong>${r.mb.toFixed(2)} MB</strong> · First spoken audio: <strong>${r.firstAudio.toFixed(1)} s</strong> · Full JSON: ${r.total.toFixed(1)} s
              </span>
            </div>
            <div class="bar-track">${bars}</div>
            <div style="font-size:0.8rem;color:var(--text-muted);margin-top:6px;">${r.verdict}</div>
          </div>`;
      }).join("");

      const eqEl = document.getElementById("lat-live-math");
      if (eqEl) {
        eqEl.innerHTML =
          `Payload = (${T} s × 2.5 Mbps) / 8 = <strong>${mb720.toFixed(2)} MB</strong> (vs <strong>${mb1080.toFixed(1)} MB</strong> at 16 Mbps) &nbsp;|&nbsp; ` +
          `Upload = (${T} s × 2.5 Mbps) / ${U} Mbps = <strong>${up720.toFixed(1)} s</strong> (vs <strong>${up1080.toFixed(1)} s</strong> at 16 Mbps) &nbsp;|&nbsp; ` +
          `Re-encode = (${T} s × 30 fps) / 100 fps ≈ <strong>${transcodeSec.toFixed(1)} s</strong> (6–30 s range for 60 s clip at 60–300 fps) &nbsp;|&nbsp; ${model.note}`;
      }
    }

    [durEl, upEl, modelEl, streamEl].forEach(el => el.addEventListener("input", render));
    streamEl.addEventListener("change", render);
    render();
  }

  /* ---------- 2. Gemini Token & Cost Modeler (Latest Verified Pricing as of Dec 2026) ---------- */
  const LATEST_PRICING = {
    carbon:   { label: "gemini-4-carbon",   inRate: 4.00, outRate: 20.00, hasCacheWriteFee: true },
    neon:     { label: "gemini-4-neon",     inRate: 3.00, outRate: 15.00, hasCacheWriteFee: true },
    hydrogen: { label: "gemini-4-hydrogen", inRate: 1.50, outRate: 7.50,  hasCacheWriteFee: true },
    helium:   { label: "gemini-helium",     inRate: 1.50, outRate: 7.50,  hasCacheWriteFee: true },
    flash:    { label: "gemini-3.8-flash",  inRate: 1.50, outRate: 7.50,  hasCacheWriteFee: false }
  };

  function computeReviewCost(params) {
    const frames = Math.ceil(Math.max(0, params.durationSec) * Math.max(1, params.fps));
    const videoTokPerFrame = params.videoRes === "HIGH" ? 280 : 70;
    const stillTokPerImg = params.stillRes === "LOW" ? 280 : (params.stillRes === "HIGH" ? 1120 : 560);
    const videoTok = frames * videoTokPerFrame;
    const stillTok = Math.max(0, params.stills) * stillTokPerImg;
    const staticBase = 8985;
    const wasteTok = params.promptMode === "duplicated" ? (29300 - 8985) : 0;
    const dynamicTok = 2400;
    const totalInput = videoTok + stillTok + staticBase + wasteTok + dynamicTok;
    const outputJson = 1500;
    const thinking = Math.max(0, params.thinkingTok);
    const totalOutput = outputJson + thinking;

    const rates = LATEST_PRICING[params.model] || LATEST_PRICING.carbon;
    const writeSurcharge = (rates.hasCacheWriteFee && params.cacheControl === "DEFAULT") ? 1.25 : 1.0;
    const effectiveInRate = rates.inRate * writeSurcharge;

    const inputUsd = (totalInput * effectiveInRate) / 1_000_000;
    const outputUsd = (totalOutput * rates.outRate) / 1_000_000;
    const totalUsd = inputUsd + outputUsd;

    return {
      frames, videoTok, stillTok, staticBase, wasteTok, dynamicTok,
      totalInput, outputJson, thinking, totalOutput,
      rates, writeSurcharge, effectiveInRate, inputUsd, outputUsd, totalUsd
    };
  }

  function initCostLab() {
    const ids = ["cost-dur", "cost-fps", "cost-vres", "cost-stills", "cost-sres", "cost-model", "cost-prompt", "cost-cache", "cost-think"];
    const els = {};
    for (const id of ids) {
      els[id] = document.getElementById(id);
      if (!els[id]) return;
    }

    function render() {
      const params = {
        durationSec: Number(els["cost-dur"].value),
        fps: Number(els["cost-fps"].value),
        videoRes: els["cost-vres"].value,
        stills: Number(els["cost-stills"].value),
        stillRes: els["cost-sres"].value,
        model: els["cost-model"].value,
        promptMode: els["cost-prompt"].value,
        cacheControl: els["cost-cache"].value,
        thinkingTok: Number(els["cost-think"].value)
      };

      document.getElementById("cost-dur-val").textContent = `${params.durationSec} s`;
      document.getElementById("cost-stills-val").textContent = `${params.stills} stills`;

      const res = computeReviewCost(params);
      const legacy = computeReviewCost({ ...params, promptMode: "duplicated", cacheControl: "DEFAULT" });
      const savingsUsd = legacy.totalUsd - res.totalUsd;
      const savingsPct = legacy.totalUsd > 0 ? (savingsUsd / legacy.totalUsd) * 100 : 0;
      const monthlyUsd = res.totalUsd * 48; // 12 sets/week × 4 weeks

      document.getElementById("cost-total-usd").textContent = `$${res.totalUsd.toFixed(4)}`;
      document.getElementById("cost-total-sub").textContent =
        `In $${res.inputUsd.toFixed(4)} + Out $${res.outputUsd.toFixed(4)}`;
      document.getElementById("cost-in-tok").textContent = res.totalInput.toLocaleString();
      document.getElementById("cost-in-sub").textContent =
        `${res.frames} frames @ $${res.effectiveInRate.toFixed(2)}/1M${res.writeSurcharge > 1 ? " (1.25× write fee!)" : ""}`;
      document.getElementById("cost-out-tok").textContent = res.totalOutput.toLocaleString();
      document.getElementById("cost-out-sub").textContent =
        `1,500 JSON + ${res.thinking.toLocaleString()} think @ $${res.rates.outRate.toFixed(2)}/1M`;
      document.getElementById("cost-monthly").textContent = `$${monthlyUsd.toFixed(2)} / mo`;
      document.getElementById("cost-monthly-sub").textContent =
        savingsUsd > 0.0001
          ? `Saves $${savingsUsd.toFixed(4)}/set (-${savingsPct.toFixed(0)}%) vs legacy ADR 7`
          : (res.writeSurcharge > 1 ? "Paying 1.25× implicit cache-write surcharge!" : "Baseline (ADR 7 / default cache)");

      const bar = document.getElementById("cost-token-bar");
      const segs = [
        { cls: "seg-video",   label: "Video",   val: res.videoTok },
        { cls: "seg-stills",  label: "Stills",  val: res.stillTok },
        { cls: "seg-static",  label: "Prompt",  val: res.staticBase },
        { cls: "seg-dynamic", label: "JSON",    val: res.dynamicTok },
        { cls: "seg-waste",   label: "Dup/Pad", val: res.wasteTok }
      ].filter(s => s.val > 0);

      bar.innerHTML = segs.map(s => {
        const pct = (s.val / res.totalInput) * 100;
        const txt = pct > 10 ? `${s.label} ${(s.val / 1000).toFixed(1)}k` : "";
        return `<div class="bar-seg ${s.cls}" style="width:${pct.toFixed(2)}%" title="${s.label}: ${s.val.toLocaleString()} tokens (${pct.toFixed(1)}%)">${txt}</div>`;
      }).join("");
    }

    ids.forEach(id => {
      els[id].addEventListener("input", render);
      els[id].addEventListener("change", render);
    });
    render();
  }

  /* ---------- 3. Three-Counter Rep Reconciliation & Trust Simulator ---------- */
  function evaluateReconciliation(s) {
    const steps = [];
    if (s.wrongLift) {
      steps.push("AI detected a different lift than filmed");
      steps.push("Trigger automatic on-device re-analysis under detected lift (+ Undo banner)");
      return {
        source: "NOT_ANALYZED",
        reason: "DIFFERENT_LIFT",
        shownReps: s.aiCount ?? s.bodyCount,
        velocityEligible: false,
        verdictClass: "v-none",
        headline: "Wrong-lift mismatch — re-running analysis under AI-detected lift",
        steps
      };
    }

    let reconciledBody = s.bodyCount;
    let bodyDroppedToCountOnly = false;

    if (s.aiCount !== null) {
      if (s.bodyCount === 0) {
        if (s.aiCount > 0) {
          bodyDroppedToCountOnly = true;
          steps.push(`Body measured 0 reps → AI provides count-only (${s.aiCount})`);
        } else {
          steps.push("Both Body and AI saw 0 completed reps");
        }
      } else {
        const effectiveFalse = s.aiTimedConflict ? 0 : Math.min(s.falseReps, s.bodyCount);
        if (s.aiTimedConflict && s.falseReps > 0) {
          steps.push("Protected phone rep(s) named in false_rep_indices because AI's own rep_times overlapped them");
        }
        const afterDrop = s.bodyCount - effectiveFalse;
        if (effectiveFalse > 0 && s.aiCount === afterDrop) {
          reconciledBody = afterDrop;
          steps.push(`Removed ${effectiveFalse} non-barbell/walkout rep(s) → ${reconciledBody} measured reps kept`);
        } else if (s.aiCount <= s.bodyCount) {
          steps.push(`AI saw ${s.aiCount} ≤ Body ${s.bodyCount} without valid false_rep_indices → keep Body's ${s.bodyCount} measured reps`);
        } else {
          if (s.aiOutsideSpan >= 2) {
            reconciledBody = 0;
            bodyDroppedToCountOnly = true;
            steps.push(`AI placed ${s.aiOutsideSpan} reps (≥ 2) outside phone's tracked time span → convert to count-only AI_ESTIMATE (${s.aiCount})`);
          } else {
            steps.push(`AI saw ${s.aiCount} > Body ${s.bodyCount}, but only ${s.aiOutsideSpan} rep(s) outside phone span (< 2) → keep Body's ${s.bodyCount} measured reps`);
          }
        }
      }
    } else {
      steps.push("Offline / no AI review yet — evaluating local sensors only");
    }

    if (s.plateMode !== "none" && s.plateEdgeClipped) {
      steps.push("Plate touched frame edge (≤ 1.5 px for ≥ 3 rep frames) → drop plate speeds & travel, retain count-only");
      if (reconciledBody > 0 && !bodyDroppedToCountOnly) {
        steps.push(`Fallback to valid Body measurements (${reconciledBody} reps)`);
        return {
          source: "MEASURED",
          reason: "NONE",
          shownReps: reconciledBody,
          velocityEligible: true,
          verdictClass: "v-measured",
          headline: `Body measurements kept (${reconciledBody} reps); clipped plate speeds suppressed`,
          steps
        };
      }
      const keptCount = s.plateCount > 0 ? s.plateCount : (s.aiCount || 0);
      return {
        source: "NOT_ANALYZED",
        reason: "PLATE_EDGE_CLIPPED",
        shownReps: keptCount,
        velocityEligible: false,
        verdictClass: "v-none",
        headline: `Count-only (${keptCount} reps) — plate left frame edge; bar speeds hidden to protect Trends`,
        steps
      };
    }

    if (s.plateMode !== "none" && s.plateCount > 0) {
      const isManual = s.plateMode === "manual";
      const bodyAndAiAgree = reconciledBody > 0 && !bodyDroppedToCountOnly && s.aiCount !== null && s.aiCount === reconciledBody;
      const plateStandsAlone = !isManual && bodyAndAiAgree && s.plateCount !== reconciledBody;

      if (plateStandsAlone) {
        steps.push(`Automatic plate count (${s.plateCount}) stood alone against agreeing Body (${reconciledBody}) + AI (${s.aiCount}) → keep Body reps`);
        return {
          source: "MEASURED",
          reason: "PLATE_COUNT_DIFFERS",
          shownReps: reconciledBody,
          velocityEligible: true,
          verdictClass: "v-measured",
          headline: `MEASURED from Body (${reconciledBody} reps) — lone automatic plate error (${s.plateCount}) overruled`,
          steps
        };
      }

      steps.push(isManual
        ? `Manual hand-picked plate (${s.plateCount} reps) always supersedes automatic agreement checks`
        : `Automatic D-FINE plate track (${s.plateCount} reps) validated and accepted as primary bar-speed sensor`);
      return {
        source: "PLATE_TRACKED",
        reason: "NONE",
        shownReps: s.plateCount,
        velocityEligible: true,
        verdictClass: "v-plate",
        headline: `PLATE_TRACKED (${s.plateCount} reps) — plate-calibrated bar speed & travel active`,
        steps
      };
    }

    if (reconciledBody > 0 && !bodyDroppedToCountOnly) {
      return {
        source: "MEASURED",
        reason: "NONE",
        shownReps: reconciledBody,
        velocityEligible: true,
        verdictClass: "v-measured",
        headline: `MEASURED from Body Pose (${reconciledBody} reps)`,
        steps
      };
    }

    if (s.aiCount !== null && s.aiCount > 0) {
      const reason = s.bodyCount > 0 ? "AI_COUNT_DIFFERS" : "LIFTER_LOST";
      return {
        source: "AI_ESTIMATE",
        reason,
        shownReps: s.aiCount,
        velocityEligible: false,
        verdictClass: "v-ai",
        headline: `AI_ESTIMATE (${s.aiCount} reps) — clickable AI rep timestamps shown; no invented speeds`,
        steps
      };
    }

    return {
      source: "NOT_ANALYZED",
      reason: "NO_REPS_FOUND",
      shownReps: 0,
      velocityEligible: false,
      verdictClass: "v-none",
      headline: "NOT_ANALYZED — no reliable counter detected completed reps",
      steps
    };
  }

  const RECON_PRESETS = [
    { label: "Clean 3-Way Match", state: { bodyCount: 5, plateMode: "auto", plateCount: 5, plateEdgeClipped: false, aiCount: 5, falseReps: 0, aiTimedConflict: false, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Occluded Side Squat (Plate Rescues)", state: { bodyCount: 0, plateMode: "auto", plateCount: 4, plateEdgeClipped: false, aiCount: 3, falseReps: 0, aiTimedConflict: false, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Trailing Re-Rack Removed", state: { bodyCount: 6, plateMode: "none", plateCount: 0, plateEdgeClipped: false, aiCount: 5, falseReps: 1, aiTimedConflict: false, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Contradictory False-Rep Blocked", state: { bodyCount: 6, plateMode: "none", plateCount: 0, plateEdgeClipped: false, aiCount: 5, falseReps: 1, aiTimedConflict: true, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Lone Auto Plate Error Overruled", state: { bodyCount: 6, plateMode: "auto", plateCount: 4, plateEdgeClipped: false, aiCount: 6, falseReps: 0, aiTimedConflict: false, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Clipped OHP Edge Guard", state: { bodyCount: 0, plateMode: "auto", plateCount: 3, plateEdgeClipped: true, aiCount: 3, falseReps: 0, aiTimedConflict: false, aiOutsideSpan: 0, wrongLift: false } },
    { label: "Phone Missed 2+ Reps Outside Span", state: { bodyCount: 3, plateMode: "none", plateCount: 0, plateEdgeClipped: false, aiCount: 5, falseReps: 0, aiTimedConflict: false, aiOutsideSpan: 2, wrongLift: false } }
  ];

  function initReconcilerSim() {
    const bodyEl = document.getElementById("rec-body");
    const plateModeEl = document.getElementById("rec-plate-mode");
    const plateEl = document.getElementById("rec-plate");
    const clipEl = document.getElementById("rec-clip");
    const aiEl = document.getElementById("rec-ai");
    const falseEl = document.getElementById("rec-false");
    const conflictEl = document.getElementById("rec-conflict");
    const outEl = document.getElementById("rec-outside");
    const wrongEl = document.getElementById("rec-wrong");
    const presetBar = document.getElementById("rec-presets");
    if (!bodyEl || !presetBar) return;

    function applyState(st) {
      bodyEl.value = st.bodyCount;
      plateModeEl.value = st.plateMode;
      plateEl.value = st.plateCount;
      clipEl.checked = st.plateEdgeClipped;
      aiEl.value = st.aiCount === null ? "-1" : String(st.aiCount);
      falseEl.value = st.falseReps;
      conflictEl.checked = st.aiTimedConflict;
      outEl.value = st.aiOutsideSpan;
      wrongEl.checked = st.wrongLift;
      render();
    }

    presetBar.innerHTML = RECON_PRESETS.map((p, i) =>
      `<button type="button" class="seg-opt ${i === 0 ? "active" : ""}" data-preset="${i}">${p.label}</button>`
    ).join("");

    presetBar.querySelectorAll(".seg-opt").forEach(btn => {
      btn.addEventListener("click", () => {
        presetBar.querySelectorAll(".seg-opt").forEach(b => b.classList.remove("active"));
        btn.classList.add("active");
        applyState(RECON_PRESETS[Number(btn.dataset.preset)].state);
      });
    });

    function render() {
      const aiRaw = Number(aiEl.value);
      const st = {
        bodyCount: Number(bodyEl.value),
        plateMode: plateModeEl.value,
        plateCount: Number(plateEl.value),
        plateEdgeClipped: clipEl.checked,
        aiCount: aiRaw < 0 ? null : aiRaw,
        falseReps: Number(falseEl.value),
        aiTimedConflict: conflictEl.checked,
        aiOutsideSpan: Number(outEl.value),
        wrongLift: wrongEl.checked
      };

      document.getElementById("rec-body-val").textContent = `${st.bodyCount} reps`;
      document.getElementById("rec-plate-val").textContent = st.plateMode === "none" ? "off" : `${st.plateCount} reps`;
      document.getElementById("rec-ai-val").textContent = st.aiCount === null ? "offline" : `${st.aiCount} reps`;
      document.getElementById("rec-false-val").textContent = `${st.falseReps}`;
      document.getElementById("rec-outside-val").textContent = `${st.aiOutsideSpan}`;

      const out = evaluateReconciliation(st);
      const panel = document.getElementById("rec-verdict");
      panel.className = `verdict-panel ${out.verdictClass}`;
      panel.innerHTML = `
        <div class="verdict-top">
          <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
            <span class="verdict-badge">${out.source}</span>
            <span class="pill pill-neutral">Reason: ${out.reason}</span>
            <span class="pill ${out.velocityEligible ? "pill-measured" : "pill-warn"}">
              ${out.velocityEligible ? "Bar Speed & Trends: ENABLED" : "Bar Speed & Trends: SUPPRESSED"}
            </span>
          </div>
          <div class="mono tabular" style="font-size:1.15rem;font-weight:800;">Shown Count: ${out.shownReps} ${out.shownReps === 1 ? "rep" : "reps"}</div>
        </div>
        <div style="font-size:0.9rem;font-weight:600;color:var(--text);">${out.headline}</div>
        <div class="decision-path">
          ${out.steps.map((step, idx) => `<span class="path-step">${idx + 1}. ${step}</span>`).join("")}
        </div>`;
    }

    [bodyEl, plateModeEl, plateEl, clipEl, aiEl, falseEl, conflictEl, outEl, wrongEl].forEach(el => {
      el.addEventListener("input", () => {
        presetBar.querySelectorAll(".seg-opt").forEach(b => b.classList.remove("active"));
        render();
      });
      el.addEventListener("change", render);
    });

    applyState(RECON_PRESETS[0].state);
  }

  return {
    computeReviewCost,
    evaluateReconciliation,
    initLatencyLab,
    initCostLab,
    initReconcilerSim
  };
})();
