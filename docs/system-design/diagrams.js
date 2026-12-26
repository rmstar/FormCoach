/* ==========================================================================
   FormCoach System Design — Interactive Animated Diagrams & Canvas Labs
   High-level plain-English readouts up front; implementation details tucked
   inside collapsible zippies. Both timeline play loops track internal
   floating-point time so animation never stalls on slider step rounding.
   ========================================================================== */

window.FC_DIAGRAMS = (function () {

  /* ---------- 1. Three-Loop Architecture Inspector ---------- */
  function initThreeLoopDiagram() {
    const svg = document.getElementById("three-loop-svg");
    const inspector = document.getElementById("loop-inspector");
    if (!svg || !inspector) return;

    function selectNode(key) {
      const node = window.FC_DATA.LOOP_NODES[key];
      if (!node) return;
      svg.querySelectorAll(".svg-node").forEach(g => {
        g.classList.toggle("selected", g.dataset.node === key);
      });
      inspector.innerHTML = `
        <div class="inspector-header">
          <div>
            <strong style="font-size:1rem;color:var(--text);">${node.title}</strong>
            <span style="margin-left:10px;font-size:var(--text-sm);color:var(--primary);font-weight:600;">${node.loop}</span>
          </div>
          <span style="font-size:var(--text-sm);color:var(--text-muted);">${node.adrs}</span>
        </div>
        <p style="margin:0 0 12px;font-size:var(--text-sm);color:var(--text-secondary);max-width:74ch;">${node.summary}</p>
        <div class="inspector-grid">
          <div class="inspector-kv"><span>Speed &amp; size budget</span><p>${node.latency}</p></div>
          <div class="inspector-kv"><span>Inputs</span><p>${node.inputs}</p></div>
          <div class="inspector-kv"><span>Outputs</span><p>${node.outputs}</p></div>
        </div>
        <details class="zippy" style="margin:12px 0 0;">
          <summary><span class="zippy-label">Implementation details <span class="zippy-tag">(formulas, APIs &amp; GitHub source links)</span></span></summary>
          <div class="zippy-body">${node.implDetails}</div>
        </details>`;
    }

    svg.querySelectorAll(".svg-node").forEach(g => {
      g.addEventListener("click", () => selectNode(g.dataset.node));
      g.addEventListener("keydown", e => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          selectNode(g.dataset.node);
        }
      });
    });

    selectNode("camera");
  }

  /* ---------- 2. Canonical Recording Clock & Exact-Frame Still Animator ---------- */
  function initTimebaseAnimator() {
    const slider = document.getElementById("tb-scrub");
    const playBtn = document.getElementById("tb-play");
    const modeSelect = document.getElementById("tb-still-mode");
    const readout = document.getElementById("tb-readout");
    const marker = document.getElementById("tb-playhead");
    const stillBox = document.getElementById("tb-still-compare");
    if (!slider || !playBtn || !modeSelect || !readout || !marker || !stillBox) return;

    const TRIM_START = 18.0;
    const ACTIVE_END = 42.6;
    const ENCODER_LAG = 0.24;
    const REP2_BOTTOM = 28.42;
    const NEAREST_SYNC = 28.00;
    let playing = false;
    let rafId = null;
    let lastTs = 0;
    let currentT = Number(slider.value) || 28.4;

    function render(tRec) {
      const clamped = Math.max(0, Math.min(60, tRec));
      const x = 60 + (clamped / 60) * 660;
      marker.setAttribute("x1", x.toFixed(1));
      marker.setAttribute("x2", x.toFixed(1));

      const tPoseRaw = clamped + ENCODER_LAG;
      const inTrim = clamped >= TRIM_START && clamped <= ACTIVE_END;
      const tClip = inTrim ? (clamped - TRIM_START) : null;
      const phase = clamped < 18.4 ? "Walk-in to barbell (trimmed out)"
        : clamped < 22.0 ? "Setup and brace"
        : clamped < 39.2 ? "Active working reps (4 reps)"
        : clamped <= ACTIVE_END ? "Walk-out tail"
        : "Walk back to tripod (trimmed out)";

      readout.innerHTML = `
        <div class="stat-tile"><div class="label">Raw recording clock (saved)</div><div class="val tabular">${clamped.toFixed(2)} s</div><div class="sub">Starts at video frame 0</div></div>
        <div class="stat-tile"><div class="label">Live pose stream clock</div><div class="val tabular">${tPoseRaw.toFixed(2)} s</div><div class="sub">Shifted by -${ENCODER_LAG.toFixed(2)} s encoder lag</div></div>
        <div class="stat-tile"><div class="label">Trimmed clip clock (cloud AI)</div><div class="val tabular">${tClip !== null ? tClip.toFixed(2) + " s" : "Trimmed out"}</div><div class="sub">Raw time minus ${TRIM_START.toFixed(1)} s trim offset</div></div>
        <div class="stat-tile"><div class="label">Current moment</div><div class="val" style="font-size:0.9rem;">${phase}</div><div class="sub">Untrimmed copy kept 24 hours</div></div>`;

      const exact = modeSelect.value === "exact";
      const captured = exact ? REP2_BOTTOM : NEAREST_SYNC;
      const errMs = Math.round((captured - REP2_BOTTOM) * 1000);
      stillBox.innerHTML = exact
        ? `<div class="callout callout-good" style="margin:0;">
             <strong>Exact-frame photo decode (FormCoach default)</strong>
             Asking for Rep 2's bottom at <code>${REP2_BOTTOM.toFixed(2)} s</code> decodes forward from the prior keyframe to the exact target frame (<strong>${errMs} ms error</strong>), capturing the true lowest point of the squat for cloud AI review and freeze-frame overlays.
           </div>`
        : `<div class="callout callout-danger" style="margin:0;">
             <strong>Fast nearest-keyframe snapshot (Rejected)</strong>
             Compressed MP4 video only saves full independent pictures ("keyframes") roughly once per second, storing pixel differences in between. Jumping straight to the nearest keyframe without decoding the frames in between snaps <code>${REP2_BOTTOM.toFixed(2)} s</code> backward to <code>${NEAREST_SYNC.toFixed(2)} s</code> (<strong>${errMs} ms early</strong>)—catching the lifter still mid-descent ~25 cm above parallel and causing false "shallow squat" criticism.
           </div>`;
    }

    function tick(ts) {
      if (!playing) return;
      if (!lastTs) lastTs = ts;
      const dt = Math.min((ts - lastTs) / 1000, 0.1);
      lastTs = ts;
      currentT += dt * 4.5;
      if (currentT > 60) currentT -= 60;
      slider.value = currentT.toFixed(2);
      render(currentT);
      rafId = requestAnimationFrame(tick);
    }

    slider.addEventListener("input", () => {
      currentT = Number(slider.value);
      render(currentT);
    });
    modeSelect.addEventListener("change", () => render(currentT));
    playBtn.addEventListener("click", () => {
      playing = !playing;
      playBtn.textContent = playing ? "Pause timeline" : "Play 60 s set";
      if (playing) {
        lastTs = 0;
        rafId = requestAnimationFrame(tick);
      } else if (rafId) {
        cancelAnimationFrame(rafId);
      }
    });

    render(currentT);
  }

  /* ---------- 3. Interactive Canvas: One-Euro Adaptive Smoothing ---------- */
  function initOneEuroCanvas() {
    const canvas = document.getElementById("one-euro-canvas");
    const minCutEl = document.getElementById("oe-mincut");
    const betaEl = document.getElementById("oe-beta");
    const glitchEl = document.getElementById("oe-glitch");
    const fixedEl = document.getElementById("oe-show-fixed");
    const statsEl = document.getElementById("oe-stats");
    if (!canvas || !minCutEl || !betaEl || !glitchEl || !fixedEl) return;

    function hashNoise(i) {
      const s = Math.sin(i * 12.9898) * 43758.5453;
      return (s - Math.floor(s)) * 2 - 1;
    }

    function alpha(cutoff, dt) {
      const tau = 1.0 / (2 * Math.PI * cutoff);
      return 1.0 / (1.0 + tau / dt);
    }

    function draw() {
      const minCutoff = Number(minCutEl.value);
      const beta = Number(betaEl.value);
      const injectGlitch = glitchEl.checked;
      const showFixed = fixedEl.checked;

      document.getElementById("oe-mincut-val").textContent = `${minCutoff.toFixed(1)} Hz`;
      document.getElementById("oe-beta-val").textContent = `${beta.toFixed(3)}`;

      const dt = 1 / 30;
      const N = 150;
      const trueY = [];
      const rawY = [];

      for (let i = 0; i < N; i++) {
        const t = i * dt;
        let y = 0.0;
        if (t >= 1.2 && t < 2.4) {
          const u = (t - 1.2) / 1.2;
          y = -55 * (0.5 - 0.5 * Math.cos(Math.PI * u));
        } else if (t >= 2.4 && t < 3.3) {
          const u = (t - 2.4) / 0.9;
          y = -55 * (0.5 + 0.5 * Math.cos(Math.PI * u));
        }
        trueY.push(y);

        let noisy = y + hashNoise(i + 7) * 2.1;
        if (injectGlitch && i === 56) noisy += 26.0;
        if (injectGlitch && i === 98) noisy -= 24.0;
        rawY.push(noisy);
      }

      const deglitched = rawY.map((val, i) => {
        if (i === 0 || i === N - 1) return val;
        const win = rawY.slice(Math.max(0, i - 2), Math.min(N, i + 3)).slice().sort((a, b) => a - b);
        const med = win[Math.floor(win.length / 2)];
        return Math.abs(val - med) > 12.0 ? med : val;
      });

      const oneEuro = [];
      let xPrev = deglitched[0];
      let dxPrev = 0;
      for (let i = 0; i < N; i++) {
        const x = deglitched[i];
        const dx = i === 0 ? 0 : (x - xPrev) / dt;
        const aD = alpha(1.0, dt);
        const edx = aD * dx + (1 - aD) * dxPrev;
        const a = alpha(minCutoff + beta * Math.abs(edx), dt);
        const xHat = a * x + (1 - a) * xPrev;
        oneEuro.push(xHat);
        xPrev = xHat;
        dxPrev = edx;
      }

      const fixedLp = [];
      let fPrev = deglitched[0];
      const aFixed = alpha(1.2, dt);
      for (let i = 0; i < N; i++) {
        fPrev = aFixed * deglitched[i] + (1 - aFixed) * fPrev;
        fixedLp.push(fPrev);
      }

      let staticSqRaw = 0, staticSqOe = 0, staticCnt = 0;
      let maxErrOe = 0, maxErrFixed = 0;
      for (let i = 5; i < 34; i++) {
        staticSqRaw += (rawY[i] - trueY[i]) ** 2;
        staticSqOe += (oneEuro[i] - trueY[i]) ** 2;
        staticCnt++;
      }
      for (let i = 72; i < 102; i++) {
        maxErrOe = Math.max(maxErrOe, Math.abs(oneEuro[i] - trueY[i]));
        maxErrFixed = Math.max(maxErrFixed, Math.abs(fixedLp[i] - trueY[i]));
      }
      const rmsRaw = Math.sqrt(staticSqRaw / staticCnt);
      const rmsOe = Math.sqrt(staticSqOe / staticCnt);

      if (statsEl) {
        statsEl.innerHTML =
          `<strong>Takeaway:</strong> An ordinary smoothing filter (amber) quiets standing wobble, but drags <strong>${maxErrFixed.toFixed(1)} cm</strong> behind the real bar during a fast 0.9 s ascent. ` +
          `The speed-adaptive One-Euro filter (teal) stays <strong>${((1 - rmsOe / rmsRaw) * 100).toFixed(0)}% quieter</strong> while standing still (${rmsRaw.toFixed(2)} → ${rmsOe.toFixed(2)} cm jitter), yet automatically loosens smoothing during fast lifts to cut lag down to <strong>${maxErrOe.toFixed(1)} cm</strong>` +
          (injectGlitch ? `—while the 5-frame median guard removes <strong>2/2</strong> single-frame spikes.` : `.`);
      }

      const cs = getComputedStyle(document.documentElement);
      const bg = cs.getPropertyValue("--bg-elevated").trim() || "#ffffff";
      const grid = cs.getPropertyValue("--border").trim() || "#e2e6ec";
      const muted = cs.getPropertyValue("--text-muted").trim() || "#5c6574";
      const colEmerald = cs.getPropertyValue("--emerald").trim() || "#0f766e";
      const colAmber = cs.getPropertyValue("--amber").trim() || "#b45309";
      const colRose = cs.getPropertyValue("--rose").trim() || "#be123c";

      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const width = Math.max(canvas.parentElement.clientWidth - 20, 280);
      const height = 225;
      canvas.width = width * dpr;
      canvas.height = height * dpr;
      canvas.style.width = width + "px";
      canvas.style.height = height + "px";

      const ctx = canvas.getContext("2d");
      ctx.scale(dpr, dpr);
      ctx.fillStyle = bg;
      ctx.fillRect(0, 0, width, height);

      const padL = 46, padR = 16, padT = 18, padB = 28;
      const plotW = width - padL - padR;
      const plotH = height - padT - padB;
      const yMin = -85, yMax = 32;

      const toX = i => padL + (i / (N - 1)) * plotW;
      const toY = v => padT + ((yMax - v) / (yMax - yMin)) * plotH;

      ctx.strokeStyle = grid;
      ctx.lineWidth = 1;
      [-60, -30, 0, 20].forEach(yv => {
        const py = toY(yv);
        ctx.beginPath();
        ctx.moveTo(padL, py);
        ctx.lineTo(width - padR, py);
        ctx.stroke();
        ctx.fillStyle = muted;
        ctx.font = "11px monospace";
        ctx.fillText(`${yv} cm`, 4, py + 4);
      });

      ctx.fillStyle = "rgba(37, 99, 235, 0.06)";
      ctx.fillRect(toX(72), padT, toX(99) - toX(72), plotH);
      ctx.fillStyle = muted;
      ctx.font = "11px sans-serif";
      ctx.fillText("Fast 0.9 s ascent", toX(73), padT + 13);

      function strokeLine(arr, color, lineW, dash) {
        ctx.save();
        ctx.strokeStyle = color;
        ctx.lineWidth = lineW;
        if (dash) ctx.setLineDash(dash);
        ctx.beginPath();
        arr.forEach((v, i) => {
          const x = toX(i), y = toY(v);
          if (i === 0) ctx.moveTo(x, y);
          else ctx.lineTo(x, y);
        });
        ctx.stroke();
        ctx.restore();
      }

      strokeLine(rawY, colRose, 1.15, [2, 2]);
      strokeLine(trueY, muted, 1.5, [5, 4]);
      if (showFixed) strokeLine(fixedLp, colAmber, 2.0, null);
      strokeLine(oneEuro, colEmerald, 2.6, null);

      if (injectGlitch) {
        [56, 98].forEach(idx => {
          ctx.fillStyle = colRose;
          ctx.beginPath();
          ctx.arc(toX(idx), toY(rawY[idx]), 4.5, 0, Math.PI * 2);
          ctx.fill();
        });
      }

      ctx.fillStyle = muted;
      ctx.font = "11px monospace";
      [0, 1, 2, 3, 4, 5].forEach(sec => {
        const x = toX(Math.min(N - 1, Math.round(sec * 30)));
        ctx.fillText(`${sec}.0s`, x - 12, height - 8);
      });
    }

    [minCutEl, betaEl, glitchEl, fixedEl].forEach(el => {
      el.addEventListener("input", draw);
      el.addEventListener("change", draw);
    });
    window.addEventListener("resize", draw);
    window.addEventListener("fc-theme-changed", draw);
    window.addEventListener("themechange", draw);
    draw();
  }

  /* ---------- 4. Plate Tracking Pipeline Stepper ---------- */
  function initPlatePipeline() {
    const grid = document.getElementById("plate-steps-grid");
    const detail = document.getElementById("plate-step-detail");
    if (!grid || !detail) return;

    const steps = window.FC_DATA.PLATE_PIPELINE_STEPS;
    grid.innerHTML = steps.map((s, idx) => `
      <div class="pipe-step ${idx === 0 ? "active" : ""}" data-step="${idx}" tabindex="0" role="button">
        <div class="pipe-step-num">Step ${s.num}</div>
        <div class="pipe-step-name">${s.name}</div>
        <div class="pipe-step-metric">${s.metric}</div>
      </div>`).join("");

    function select(idx) {
      const s = steps[idx];
      const fname = s.codePath.split("/").pop();
      const url = window.FC_DATA.GH_BASE + s.codePath;
      grid.querySelectorAll(".pipe-step").forEach((el, i) => el.classList.toggle("active", i === idx));
      detail.innerHTML = `
        <strong>Step ${s.num}: ${s.name} (${s.metric})</strong>
        <p style="margin:0 0 6px;">${s.detail}</p>
        <div style="font-size:0.78rem;color:var(--text-muted);">Source file: <a href="${url}" target="_blank" rel="noopener"><code>${fname}</code> ↗</a></div>`;
    }

    grid.querySelectorAll(".pipe-step").forEach(el => {
      const idx = Number(el.dataset.step);
      el.addEventListener("click", () => select(idx));
      el.addEventListener("keydown", e => {
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); select(idx); }
      });
    });

    select(0);
  }

  /* ---------- 5. Playable Live Lift-Cycle & Cue-Arbiter Timeline ---------- */
  function initCueTimeline() {
    const playBtn = document.getElementById("cue-play");
    const scrubEl = document.getElementById("cue-scrub");
    const modeEl = document.getElementById("cue-mode");
    const audioEl = document.getElementById("cue-audio");
    const covEl = document.getElementById("cue-cov");
    const playhead = document.getElementById("cue-playhead");
    const statusEl = document.getElementById("cue-live-status");
    if (!playBtn || !scrubEl || !modeEl || !audioEl || !covEl || !playhead || !statusEl) return;

    let playing = false;
    let rafId = null;
    let lastTs = 0;
    let currentT = Number(scrubEl.value) || 4.6;

    function render(t) {
      const cov = Number(covEl.value);
      document.getElementById("cue-cov-val").textContent = `${cov}%`;

      const x = 40 + (t / 6.0) * 680;
      playhead.setAttribute("x1", x.toFixed(1));
      playhead.setAttribute("x2", x.toFixed(1));

      const mode = modeEl.value;
      const isBt = audioEl.value === "bluetooth";
      const audioDelayMs = isBt ? 200 : 18;
      const posePass = cov >= 80;

      let phaseName = "";
      let cueState = "";

      if (t < 1.2) {
        phaseName = "Setup and arming";
        cueState = "Pressing Start arms live coaching right away. Framing checks headroom and camera angle before rep 1.";
      } else if (t < 2.8) {
        phaseName = "Lowering phase (eccentric)";
        if (mode === "B") {
          if (!posePass) {
            cueState = `Cue suppressed: body visibility on this rep was ${cov}%, below the 80% minimum.`;
          } else if (isBt) {
            cueState = `Mode B pacing cue triggers (~${audioDelayMs} ms delay on Bluetooth earbuds; phone speaker is recommended for Mode B).`;
          } else {
            cueState = `Mode B brief external cue plays on the phone speaker in under 20 ms.`;
          }
        } else {
          cueState = mode === "A" ? "Silent while lowering the bar (Mode A waits for the rest pause between reps)." : "Silent (Mode C counts reps aloud without form cues).";
        }
      } else if (t < 4.1) {
        phaseName = "Lifting phase (concentric — peak effort)";
        cueState = "Hard silence enforced: zero voice cues are ever allowed while pushing or pulling the bar.";
      } else {
        phaseName = "Pause between reps (bar speed < 8 cm/s)";
        if (mode === "C") {
          cueState = "Rep counted aloud only (Mode C keeps form coaching for post-set review).";
        } else if (!posePass) {
          cueState = `Rep counted aloud ("Two"), but form cue suppressed because visibility (${cov}%) fell below 80%.`;
        } else {
          cueState = `Rep counted aloud plus the single highest-priority coaching cue (~${audioDelayMs} ms audio delay on ${isBt ? "Bluetooth" : "phone speaker"}).`;
        }
      }

      statusEl.innerHTML = `<strong>t = ${t.toFixed(2)} s · ${phaseName}</strong>${cueState}`;
    }

    function tick(ts) {
      if (!playing) return;
      if (!lastTs) lastTs = ts;
      const dt = Math.min((ts - lastTs) / 1000, 0.1);
      lastTs = ts;
      currentT += dt * 0.9;
      if (currentT > 6.0) currentT -= 6.0;
      scrubEl.value = currentT.toFixed(2);
      render(currentT);
      rafId = requestAnimationFrame(tick);
    }

    scrubEl.addEventListener("input", () => {
      currentT = Number(scrubEl.value);
      render(currentT);
    });
    [modeEl, audioEl, covEl].forEach(el => {
      el.addEventListener("input", () => render(currentT));
      el.addEventListener("change", () => render(currentT));
    });

    playBtn.addEventListener("click", () => {
      playing = !playing;
      playBtn.textContent = playing ? "Pause rep cycle" : "Play 6 s rep cycle";
      if (playing) {
        lastTs = 0;
        rafId = requestAnimationFrame(tick);
      } else if (rafId) {
        cancelAnimationFrame(rafId);
      }
    });

    render(currentT);
  }

  /* ---------- 6. Interactive Local SQLite Table Explorer ---------- */
  function initRoomExplorer() {
    const grid = document.getElementById("room-table-grid");
    const detail = document.getElementById("room-table-detail");
    if (!grid || !detail) return;

    const tables = window.FC_DATA.ROOM_TABLES;
    grid.innerHTML = tables.map((t, i) => `
      <div class="pipe-step ${i === 3 ? "active" : ""}" data-tbl="${i}" tabindex="0" role="button">
        <div class="pipe-step-num">${t.group}</div>
        <div class="pipe-step-name mono" style="font-size:0.78rem;">${t.name}</div>
        <div class="pipe-step-metric">${t.fk === "—" ? "Root table" : t.fk}</div>
      </div>`).join("");

    function select(idx) {
      const t = tables[idx];
      grid.querySelectorAll(".pipe-step").forEach((el, i) => el.classList.toggle("active", i === idx));
      detail.innerHTML = `
        <strong><code>${t.name}</code> (${t.group} · Primary key: ${t.pk} · Foreign key: ${t.fk})</strong>
        <p style="margin:0 0 6px;">${t.desc}</p>
        <div style="font-size:0.78rem;color:var(--text-muted);">Key columns: <code>${t.fields}</code></div>`;
    }

    grid.querySelectorAll(".pipe-step").forEach(el => {
      const idx = Number(el.dataset.tbl);
      el.addEventListener("click", () => select(idx));
      el.addEventListener("keydown", e => {
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); select(idx); }
      });
    });

    select(3);
  }

  return {
    initThreeLoopDiagram,
    initTimebaseAnimator,
    initOneEuroCanvas,
    initPlatePipeline,
    initCueTimeline,
    initRoomExplorer
  };
})();
