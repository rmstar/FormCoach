/* ==========================================================================
   FormCoach System Design — Application Bootstrap, Filters, Navigation & Theme
   ========================================================================== */

(function () {
  const D = window.FC_DATA;

  function citePill(id) {
    return `<a class="cite" href="#cite-${id}" data-cite="${id}" title="Jump to Primary Source [${id}]">[${id}]</a>`;
  }

  function escapeHtml(s) {
    return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  }

  /* ---------- Render Opening Summary Strip & Glossary ---------- */
  function renderMetrics() {
    const el = document.getElementById("kpi-grid");
    if (!el) return;
    el.innerHTML = D.METRICS.map(m => `
      <div class="summary-metric">
        <div class="val tabular">${m.value}</div>
        <div class="lbl">${m.label}${m.cite ? ` ${citePill(m.cite)}` : ""}</div>
        <div class="sub">${m.sub}</div>
      </div>`).join("");
  }

  function renderGlossary() {
    const body = document.getElementById("glossary-body");
    if (!body || !D.GLOSSARY) return;
    body.innerHTML = D.GLOSSARY.map(g => `
      <tr>
        <td style="font-weight:700;color:var(--text);white-space:nowrap;">${g.term}</td>
        <td style="white-space:nowrap;color:var(--text-muted);">${g.kind}</td>
        <td>${g.meaning}</td>
      </tr>`).join("");
  }

  /* ---------- Render Filterable ADR Registry ---------- */
  let activeDomain = "All";
  let activeStatus = "All";
  let searchQuery = "";

  function renderAdrs() {
    const list = document.getElementById("adr-list");
    const countEl = document.getElementById("adr-count");
    if (!list) return;

    const q = searchQuery.trim().toLowerCase();
    const filtered = D.ADRS.filter(a => {
      if (activeDomain !== "All" && a.domain !== activeDomain) return false;
      if (activeStatus !== "All" && a.status !== activeStatus) return false;
      if (q) {
        const hay = [
          `adr ${a.num}`, a.title, a.domain, a.summary, a.context, a.decision,
          ...a.alternatives.map(x => `${x.option} ${x.reason}`),
          ...a.pros, ...a.cons
        ].join(" ").toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    if (countEl) countEl.textContent = `Showing ${filtered.length} of ${D.ADRS.length} decisions`;

    if (filtered.length === 0) {
      list.innerHTML = `<div class="callout">No decisions match the current filter or search. Clear the search box or switch back to "All".</div>`;
      return;
    }

    list.innerHTML = filtered.map((a, idx) => {
      const isSup = a.status === "Superseded";
      const statusBadge = isSup
        ? `<span class="pill pill-warn">Replaced by ADR ${a.supersededBy}</span>`
        : `<span class="pill pill-measured">Accepted</span>`;
      const altRows = a.alternatives.map(alt => {
        const citeHtml = Array.isArray(alt.cite)
          ? alt.cite.map(citePill).join(" ")
          : (alt.cite ? citePill(alt.cite) : "");
        return `
          <tr>
            <td style="font-weight:600;color:var(--text);">${alt.option}</td>
            <td>${alt.reason} ${citeHtml}</td>
          </tr>`;
      }).join("");

      const adrGhUrl = D.GH_BASE + "docs/" + a.file.replace(/^\.\.\//, "");
      const expanded = idx === 0 && !q && activeDomain === "All" && activeStatus === "All";
      return `
        <article class="adr-card ${isSup ? "superseded" : ""} ${expanded ? "expanded" : ""}" id="adr-${a.num}">
          <button type="button" class="adr-head" aria-expanded="${expanded}">
            <div class="adr-title-wrap">
              <div class="adr-meta-row">
                <span class="adr-num">ADR ${a.num}</span>
                ${statusBadge}
                <span style="color:var(--text-muted);">${a.domain} · ${a.date}</span>
              </div>
              <div class="adr-title">${a.title}</div>
              <div class="adr-summary">${a.summary}</div>
            </div>
            <span class="adr-chevron" aria-hidden="true">▾</span>
          </button>
          <div class="adr-body">
            <div class="adr-section-grid">
              <div class="adr-block">
                <h4>Problem &amp; competing constraints</h4>
                <div>${a.context}</div>
              </div>
              <div class="adr-block">
                <h4>Chosen design</h4>
                <p>${a.decision}</p>
              </div>
            </div>

            <div class="adr-block" style="margin-top:14px;">
              <h4>Rejected alternatives &amp; why</h4>
              <div class="table-wrap" style="margin:6px 0 0;">
                <table>
                  <thead><tr><th style="width:32%;">Alternative rejected</th><th>Reason for rejecting</th></tr></thead>
                  <tbody>${altRows}</tbody>
                </table>
              </div>
            </div>

            <div class="adr-section-grid">
              <div class="adr-block">
                <h4>Benefits</h4>
                <ul>${a.pros.map(p => `<li>${p}</li>`).join("")}</ul>
              </div>
              <div class="adr-block">
                <h4>Trade-offs &amp; costs</h4>
                <ul>${a.cons.map(c => `<li>${c}</li>`).join("")}</ul>
              </div>
            </div>

            <div style="margin-top:12px;display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px;font-size:var(--text-sm);color:var(--text-muted);">
              <span>${a.cites.length ? `External sources: ${a.cites.map(citePill).join(" ")}` : ""}</span>
              <div style="display:flex;align-items:center;gap:10px;">
                <button type="button" class="section-comment-btn adr-comment-trigger" data-adr-id="adr-${a.num}" data-adr-title="ADR ${a.num}: ${a.title.replace(/"/g, "&quot;")}">💬 Comment on ADR ${a.num}</button>
                <a href="${adrGhUrl}" target="_blank" rel="noopener">Full ADR ${a.num} on GitHub ↗</a>
              </div>
            </div>
          </div>
        </article>`;
    }).join("");

    list.querySelectorAll(".adr-head").forEach(btn => {
      btn.addEventListener("click", () => {
        const card = btn.closest(".adr-card");
        const isOpen = card.classList.toggle("expanded");
        btn.setAttribute("aria-expanded", String(isOpen));
      });
    });

    list.querySelectorAll(".adr-comment-trigger").forEach(btn => {
      btn.addEventListener("click", () => {
        if (window.FC_COMMENTS) {
          window.FC_COMMENTS.openComposer({
            sectionId: btn.dataset.adrId,
            sectionTitle: btn.dataset.adrTitle,
            quote: "",
            contextBefore: "",
            contextAfter: ""
          });
        }
      });
    });
  }

  function initAdrControls() {
    const domains = ["All", "Architecture", "Video & Time", "On-Device Vision", "Cloud AI & Cost", "Coaching & Trust", "Storage & Roadmap"];
    const bar = document.getElementById("adr-domain-chips");
    if (bar) {
      bar.innerHTML = domains.map(dom =>
        `<button type="button" class="seg-opt ${dom === "All" ? "active" : ""}" data-domain="${dom}">${dom}</button>`
      ).join("");
      bar.querySelectorAll(".seg-opt").forEach(btn => {
        btn.addEventListener("click", () => {
          bar.querySelectorAll(".seg-opt").forEach(b => b.classList.remove("active"));
          btn.classList.add("active");
          activeDomain = btn.dataset.domain;
          renderAdrs();
        });
      });
    }

    const statusEl = document.getElementById("adr-status-filter");
    if (statusEl) {
      statusEl.addEventListener("change", () => {
        activeStatus = statusEl.value;
        renderAdrs();
      });
    }

    const expandAllBtn = document.getElementById("adr-expand-all");
    if (expandAllBtn) {
      let expandedAll = false;
      expandAllBtn.addEventListener("click", () => {
        expandedAll = !expandedAll;
        expandAllBtn.textContent = expandedAll ? "Collapse all" : "Expand all";
        document.querySelectorAll("#adr-list .adr-card").forEach(c => {
          c.classList.toggle("expanded", expandedAll);
          const head = c.querySelector(".adr-head");
          if (head) head.setAttribute("aria-expanded", String(expandedAll));
        });
      });
    }
  }

  /* ---------- Render Structured Tables & New Sections ---------- */
  function renderModelComparison() {
    const tbody = document.getElementById("model-comparison-body");
    if (!tbody || !D.MODEL_COMPARISON) return;
    tbody.innerHTML = D.MODEL_COMPARISON.map(m => `
      <tr class="${m.chosen ? "row-chosen" : ""}">
        <td>
          <div style="font-weight:700;color:var(--text);">${m.model}</div>
          <div style="font-size:0.76rem;color:var(--text-muted);">${m.role}</div>
        </td>
        <td class="tabular" style="white-space:nowrap;">${m.pricing}<div style="font-size:0.76rem;color:var(--primary);font-weight:600;">${m.estCost}</div></td>
        <td>${m.repEasy}</td>
        <td>${m.repHard}</td>
        <td>${m.latency}</td>
        <td>${m.reliability}</td>
        <td>${m.notes}</td>
      </tr>`).join("");
  }

  function renderGeminiPrompts() {
    const host = document.getElementById("gemini-prompts-container");
    if (!host || !D.GEMINI_PROMPTS) return;
    host.innerHTML = D.GEMINI_PROMPTS.map(p => {
      const ghUrl = D.GH_BASE + p.sourcePath;
      const fileName = p.sourcePath.split("/").pop();
      return `
        <details class="zippy">
          <summary><span class="zippy-label">${p.title}</span></summary>
          <div class="zippy-body">
            <p style="margin-top:0;">${p.summary} (<a href="${ghUrl}" target="_blank" rel="noopener">View source in <code>${fileName}</code> ↗</a>)</p>
            <pre class="prompt-pre">${escapeHtml(p.body)}</pre>
          </div>
        </details>`;
    }).join("");
  }

  function renderMergeRulesReference() {
    const srcBody = document.getElementById("data-sources-body");
    if (srcBody && D.DATA_SOURCES_MATRIX) {
      srcBody.innerHTML = D.DATA_SOURCES_MATRIX.map(d => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${d.source}</td>
          <td>${d.measures}</td>
          <td>${d.strengths}</td>
          <td>${d.weaknesses}</td>
        </tr>`).join("");
    }
    const rulesBody = document.getElementById("merge-rules-body");
    if (rulesBody && D.MERGE_RULES) {
      rulesBody.innerHTML = D.MERGE_RULES.map(r => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${r.rule}</td>
          <td>${r.logic}</td>
          <td>${r.why}</td>
        </tr>`).join("");
    }
  }

  function renderResourceTables() {
    const rBody = document.getElementById("resource-metrics-body");
    if (rBody && D.RESOURCE_METRICS) {
      rBody.innerHTML = D.RESOURCE_METRICS.map(r => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${r.area}</td>
          <td class="tabular" style="font-weight:600;color:var(--text);">${r.measured}</td>
          <td><span class="pill ${r.provenance.includes("Measured") ? "pill-measured" : "pill-warn"}">${r.provenance}</span></td>
          <td>${r.detail}</td>
        </tr>`).join("");
    }
    const retBody = document.getElementById("retention-scenarios-body");
    if (retBody && D.RETENTION_SCENARIOS) {
      retBody.innerHTML = D.RETENTION_SCENARIOS.map(s => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${s.policy}</td>
          <td style="white-space:nowrap;">${s.setsPerWeek}</td>
          <td class="tabular" style="font-weight:700;color:var(--primary);white-space:nowrap;">${s.typicalDisk}</td>
          <td class="tabular" style="white-space:nowrap;">${s.worstCase}</td>
          <td>${s.notes}</td>
        </tr>`).join("");
    }
  }

  function renderExtensibilityTable() {
    const tbody = document.getElementById("extensibility-body");
    if (!tbody || !D.EXTENSIBILITY_MATRIX) return;
    tbody.innerHTML = D.EXTENSIBILITY_MATRIX.map(e => `
      <tr>
        <td>
          <div style="font-weight:700;color:var(--text);">${e.exercise}</div>
          <div style="font-size:0.76rem;color:var(--text-muted);">${e.category}</div>
        </td>
        <td><span class="pill ${e.feasClass}">${e.feasibility}</span><div style="font-size:0.76rem;color:var(--text-muted);margin-top:4px;">Effort: ${e.effort}</div></td>
        <td>${e.poseFit}</td>
        <td>${e.plateFit}</td>
        <td>${e.gaps}</td>
      </tr>`).join("");
  }

  function renderPoseTable() {
    const tbody = document.getElementById("pose-backends-body");
    if (!tbody) return;
    tbody.innerHTML = D.POSE_BACKENDS.map(b => `
      <tr class="${b.chosen ? "row-chosen" : ""}">
        <td>${b.name}</td>
        <td>${b.keypoints}</td>
        <td>${b.coords}</td>
        <td>${b.runtime}</td>
        <td><span class="pill ${b.license.includes("Blocked") ? "pill-danger" : (b.chosen ? "pill-measured" : "pill-neutral")}">${b.license}</span></td>
        <td>${b.verdict}</td>
      </tr>`).join("");
  }

  function renderPlateSizingTable() {
    const tbody = document.getElementById("plate-sizing-body");
    if (tbody) {
      tbody.innerHTML = D.PLATE_SIZING_OPTIONS.map(o => `
        <tr class="${o.chosen ? "row-chosen" : ""}">
          <td>${o.method}</td>
          <td>${o.measured}</td>
          <td>${o.verdict}</td>
        </tr>`).join("");
    }
    const camLimBody = document.getElementById("single-cam-limits-body");
    if (camLimBody && D.SINGLE_CAMERA_LIMITS) {
      camLimBody.innerHTML = D.SINGLE_CAMERA_LIMITS.map(item => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${item.limit}</td>
          <td>${item.physics}</td>
          <td>${item.mitigation}</td>
        </tr>`).join("");
    }
    const idealBody = document.getElementById("ideal-setups-body");
    if (idealBody && D.IDEAL_SETUPS) {
      idealBody.innerHTML = D.IDEAL_SETUPS.map((s, i) => `
        <tr class="${i === 0 ? "row-chosen" : ""}">
          <td>
            <div style="font-weight:700;color:var(--text);">${s.setup}</div>
            <div style="margin-top:4px;"><span class="pill ${s.badgeClass}">${s.badge}</span></div>
          </td>
          <td>${s.solves}</td>
          <td>${s.tradeoffs}</td>
        </tr>`).join("");
    }
  }

  function renderRulePruningTable() {
    const tbody = document.getElementById("rule-pruning-body");
    if (!tbody) return;
    tbody.innerHTML = D.RULE_PRUNING.map(r => `
      <tr>
        <td style="font-weight:700;color:var(--text);">${r.check}</td>
        <td>${r.evidence}</td>
        <td>${r.action}</td>
        <td><span class="pill pill-math">${r.adr}</span></td>
      </tr>`).join("");
  }

  function renderQualityGatesTable() {
    const tbody = document.getElementById("quality-gates-body");
    if (!tbody) return;
    tbody.innerHTML = D.QUALITY_GATES.map(g => `
      <tr>
        <td style="font-weight:700;color:var(--text);">${g.gate}</td>
        <td><code>${g.cmd}</code></td>
        <td class="tabular" style="font-weight:600;color:var(--text);">${g.result}</td>
        <td>${g.note}</td>
      </tr>`).join("");
  }

  /* ---------- Render 4-Stage Roadmap & Open Gaps ---------- */
  function renderRoadmap() {
    const grid = document.getElementById("roadmap-grid");
    const detail = document.getElementById("roadmap-detail");
    if (!grid || !detail) return;

    grid.innerHTML = D.ROADMAP_STAGES.map((st, idx) => `
      <div class="stage-card ${idx === 1 ? "active" : ""}" data-stage="${idx}" tabindex="0" role="button">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:6px;">
          <span class="stage-num">${st.stage}</span>
          <span class="pill ${st.statusClass}">${st.status}</span>
        </div>
        <div class="stage-title">${st.title}</div>
        <div class="stage-desc">${st.summary}</div>
        <div style="font-size:0.78rem;color:var(--primary);font-weight:600;margin-top:8px;">${st.cost}</div>
      </div>`).join("");

    function select(idx) {
      const st = D.ROADMAP_STAGES[idx];
      grid.querySelectorAll(".stage-card").forEach((c, i) => c.classList.toggle("active", i === idx));
      detail.innerHTML = `
        <div style="display:flex;flex-wrap:wrap;align-items:baseline;justify-content:space-between;gap:8px;margin-bottom:8px;">
          <strong style="font-size:1rem;color:var(--text);">${st.stage}: ${st.title}</strong>
          <span style="font-size:var(--text-sm);color:var(--text-muted);">${st.status} · ${st.cost}</span>
        </div>
        <p style="margin:0 0 10px;font-size:var(--text-sm);color:var(--text-secondary);max-width:74ch;">${st.details}</p>
        <div class="callout" style="margin:0;"><strong>Exit criteria before advancing</strong>${st.exitGate}</div>`;
    }

    grid.querySelectorAll(".stage-card").forEach(c => {
      const idx = Number(c.dataset.stage);
      c.addEventListener("click", () => select(idx));
      c.addEventListener("keydown", e => {
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); select(idx); }
      });
    });

    select(1);

    const gapsBody = document.getElementById("open-gaps-body");
    if (gapsBody) {
      gapsBody.innerHTML = D.OPEN_GAPS.map(g => `
        <tr>
          <td style="font-weight:700;color:var(--text);">${g.area}</td>
          <td>${g.gap}</td>
          <td>${g.impact}</td>
        </tr>`).join("");
    }
  }

  /* ---------- Render Primary Sources Bibliography ---------- */
  let activeCiteCat = "All";

  function renderCitations() {
    const grid = document.getElementById("citation-grid");
    if (!grid) return;
    const q = searchQuery.trim().toLowerCase();

    const filtered = D.CITATIONS.filter(c => {
      if (activeCiteCat !== "All" && c.category !== activeCiteCat) return false;
      if (q) {
        const hay = `[${c.id}] ${c.category} ${c.title} ${c.meta}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    grid.innerHTML = filtered.map(c => `
      <div class="citation-card" id="cite-${c.id}">
        <div class="citation-top">
          <span class="citation-id">[${c.id}]</span>
          <span style="color:var(--text-muted);">${c.category}</span>
        </div>
        <div class="citation-title">${c.title}</div>
        <div class="citation-meta">${c.meta}</div>
        ${c.url ? `<div style="margin-top:4px;font-size:var(--text-sm);"><a href="${c.url}" target="_blank" rel="noopener">Open primary source ↗</a></div>` : `<div style="margin-top:4px;font-size:0.78rem;color:var(--text-muted);">Print-era review (no digital DOI)</div>`}
      </div>`).join("");
  }

  function initCitationControls() {
    const cats = ["All", "Vision & Signal", "Platform & API", "Sports Science", "Architecture"];
    const bar = document.getElementById("cite-cat-chips");
    if (!bar) return;
    bar.innerHTML = cats.map(cat =>
      `<button type="button" class="seg-opt ${cat === "All" ? "active" : ""}" data-cat="${cat}">${cat}</button>`
    ).join("");
    bar.querySelectorAll(".seg-opt").forEach(btn => {
      btn.addEventListener("click", () => {
        bar.querySelectorAll(".seg-opt").forEach(b => b.classList.remove("active"));
        btn.classList.add("active");
        activeCiteCat = btn.dataset.cat;
        renderCitations();
      });
    });
  }

  /* ---------- Citation Jump ---------- */
  function initCitationLinks() {
    document.addEventListener("click", e => {
      const a = e.target.closest("a.cite");
      if (!a) return;
      const id = a.dataset.cite;
      if (!id) return;
      e.preventDefault();
      let target = document.getElementById(`cite-${id}`);
      if (!target) {
        activeCiteCat = "All";
        searchQuery = "";
        const sInput = document.getElementById("global-search");
        if (sInput) sInput.value = "";
        document.querySelectorAll("#cite-cat-chips .seg-opt").forEach(b => b.classList.toggle("active", b.dataset.cat === "All"));
        renderCitations();
        renderAdrs();
        target = document.getElementById(`cite-${id}`);
      }
      if (target) {
        target.scrollIntoView({ behavior: "smooth", block: "center" });
        target.classList.remove("highlight");
        void target.offsetWidth;
        target.classList.add("highlight");
        setTimeout(() => target.classList.remove("highlight"), 2200);
      }
    });
  }

  /* ---------- Global Search ---------- */
  function initSearch() {
    const input = document.getElementById("global-search");
    const clearBtn = document.getElementById("search-clear");
    if (!input || !clearBtn) return;

    function update() {
      searchQuery = input.value;
      clearBtn.classList.toggle("visible", searchQuery.length > 0);
      renderAdrs();
      renderCitations();
    }

    input.addEventListener("input", update);
    clearBtn.addEventListener("click", () => { input.value = ""; update(); input.focus(); });

    document.addEventListener("keydown", e => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        input.focus();
      }
    });
  }

  /* ---------- Theme Toggle ---------- */
  function initTheme() {
    const btn = document.getElementById("theme-toggle");
    const stored = localStorage.getItem("fc-theme");
    const initial = stored || "light";

    function apply(mode) {
      document.documentElement.setAttribute("data-theme", mode);
      if (btn) btn.textContent = mode === "dark" ? "☀ Light" : "☾ Dark";
      window.dispatchEvent(new Event("fc-theme-changed"));
    }

    apply(initial);
    if (btn) {
      btn.addEventListener("click", () => {
        const next = document.documentElement.getAttribute("data-theme") === "dark" ? "light" : "dark";
        localStorage.setItem("fc-theme", next);
        apply(next);
      });
    }
  }

  /* ---------- Scroll-Spy & Mobile Drawer ---------- */
  function initNavigation() {
    const sidebar = document.getElementById("sidebar");
    const backdrop = document.getElementById("drawer-backdrop");
    const menuBtn = document.getElementById("mobile-menu-btn");

    function closeDrawer() {
      sidebar && sidebar.classList.remove("open");
      backdrop && backdrop.classList.remove("open");
    }

    if (menuBtn) {
      menuBtn.addEventListener("click", () => {
        sidebar.classList.toggle("open");
        backdrop.classList.toggle("open");
      });
    }
    if (backdrop) backdrop.addEventListener("click", closeDrawer);

    const links = Array.from(document.querySelectorAll(".toc-link"));
    links.forEach(l => l.addEventListener("click", closeDrawer));

    const sections = links.map(l => document.querySelector(l.getAttribute("href"))).filter(Boolean);
    if ("IntersectionObserver" in window && sections.length) {
      const obs = new IntersectionObserver(entries => {
        entries.forEach(entry => {
          if (entry.isIntersecting) {
            const id = "#" + entry.target.id;
            links.forEach(l => l.classList.toggle("active", l.getAttribute("href") === id));
          }
        });
      }, { rootMargin: "-18% 0px -70% 0px", threshold: 0 });
      sections.forEach(s => obs.observe(s));
    }
  }

  document.addEventListener("DOMContentLoaded", () => {
    initTheme();
    initNavigation();
    renderMetrics();
    renderGlossary();
    initAdrControls();
    renderAdrs();
    renderModelComparison();
    renderGeminiPrompts();
    renderMergeRulesReference();
    renderResourceTables();
    renderExtensibilityTable();
    renderPoseTable();
    renderPlateSizingTable();
    renderRulePruningTable();
    renderQualityGatesTable();
    renderRoadmap();
    initCitationControls();
    renderCitations();
    initCitationLinks();
    initSearch();

    window.FC_SIMULATORS.initLatencyLab();
    window.FC_SIMULATORS.initCostLab();
    window.FC_SIMULATORS.initReconcilerSim();

    window.FC_DIAGRAMS.initThreeLoopDiagram();
    window.FC_DIAGRAMS.initTimebaseAnimator();
    window.FC_DIAGRAMS.initOneEuroCanvas();
    window.FC_DIAGRAMS.initPlatePipeline();
    window.FC_DIAGRAMS.initCueTimeline();
    window.FC_DIAGRAMS.initRoomExplorer();
  });
})();
