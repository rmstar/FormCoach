/* ==========================================================================
   FormCoach System Design — Inline Text-Selection & Section Commenting Engine
   Supports two-way live JSON sync via serve.py (/api/comments) with automatic
   localStorage fallback + 1-click Markdown copy & JSON import/export.
   ========================================================================== */

window.FC_COMMENTS = (function () {
  const LS_KEY = "fc-system-design-comments-v1";
  let comments = [];
  let backendOnline = false;
  let activeFilter = "open"; // open | resolved | all
  let draftAnchor = null;    // { sectionId, sectionTitle, quote, contextBefore, contextAfter }
  let drawerOpen = false;
  let pollTimer = null;
  let lastSnapshot = "";

  function esc(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function fmtTime(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      return d.toLocaleString(undefined, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
    } catch (_) {
      return iso;
    }
  }

  function genId(prefix) {
    return prefix + "-" + Math.random().toString(36).slice(2, 10);
  }

  function saveLocal() {
    try {
      localStorage.setItem(LS_KEY, JSON.stringify(comments));
    } catch (_) {}
  }

  function loadLocal() {
    try {
      const raw = localStorage.getItem(LS_KEY);
      const parsed = raw ? JSON.parse(raw) : [];
      return Array.isArray(parsed) ? parsed : [];
    } catch (_) {
      return [];
    }
  }

  /* ---------- Storage Sync (Server API + LocalStorage Fallback) ---------- */
  async function fetchComments(silent) {
    if (window.location.protocol === "http:" || window.location.protocol === "https:") {
      try {
        const res = await fetch("/api/comments", { cache: "no-store" });
        if (res.ok) {
          const data = await res.json();
          backendOnline = true;
          const incoming = Array.isArray(data.comments) ? data.comments : [];
          const snap = JSON.stringify(incoming);
          if (snap !== lastSnapshot) {
            lastSnapshot = snap;
            comments = incoming;
            saveLocal();
            renderAll();
          } else if (!silent) {
            renderSyncStatus();
          }
          return;
        }
      } catch (_) {
        // Fall back quietly to localStorage
      }
    }
    backendOnline = false;
    if (!silent) {
      comments = loadLocal();
      renderAll();
    }
  }

  async function createComment(anchor, text) {
    const trimmed = text.trim();
    if (!trimmed) return;
    if (backendOnline) {
      const res = await fetch("/api/comments", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          sectionId: anchor.sectionId,
          sectionTitle: anchor.sectionTitle,
          quote: anchor.quote || "",
          contextBefore: anchor.contextBefore || "",
          contextAfter: anchor.contextAfter || "",
          author: "user",
          text: trimmed
        })
      });
      if (res.ok) {
        const data = await res.json();
        comments.unshift(data.comment);
        lastSnapshot = JSON.stringify(comments);
        saveLocal();
        renderAll();
        return data.comment;
      }
    }
    const now = new Date().toISOString();
    const c = {
      id: genId("c"),
      sectionId: anchor.sectionId,
      sectionTitle: anchor.sectionTitle,
      quote: anchor.quote || "",
      contextBefore: anchor.contextBefore || "",
      contextAfter: anchor.contextAfter || "",
      status: "open",
      createdAt: now,
      updatedAt: now,
      messages: [{ id: genId("m"), author: "user", text: trimmed, action: null, createdAt: now }]
    };
    comments.unshift(c);
    saveLocal();
    renderAll();
    return c;
  }

  async function addReply(id, text) {
    const trimmed = text.trim();
    if (!trimmed) return;
    if (backendOnline) {
      const res = await fetch(`/api/comments/${encodeURIComponent(id)}/replies`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ author: "user", text: trimmed })
      });
      if (res.ok) {
        const data = await res.json();
        const idx = comments.findIndex(c => c.id === id);
        if (idx >= 0) comments[idx] = data.comment;
        lastSnapshot = JSON.stringify(comments);
        saveLocal();
        renderAll();
        return;
      }
    }
    const target = comments.find(c => c.id === id);
    if (!target) return;
    const now = new Date().toISOString();
    target.messages = target.messages || [];
    target.messages.push({ id: genId("m"), author: "user", text: trimmed, action: null, createdAt: now });
    target.updatedAt = now;
    saveLocal();
    renderAll();
  }

  async function toggleStatus(id) {
    const target = comments.find(c => c.id === id);
    if (!target) return;
    const nextStatus = target.status === "resolved" ? "open" : "resolved";
    if (backendOnline) {
      const res = await fetch(`/api/comments/${encodeURIComponent(id)}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ status: nextStatus })
      });
      if (res.ok) {
        const data = await res.json();
        const idx = comments.findIndex(c => c.id === id);
        if (idx >= 0) comments[idx] = data.comment;
        lastSnapshot = JSON.stringify(comments);
        saveLocal();
        renderAll();
        return;
      }
    }
    target.status = nextStatus;
    target.updatedAt = new Date().toISOString();
    saveLocal();
    renderAll();
  }

  async function deleteThread(id) {
    if (backendOnline) {
      await fetch(`/api/comments/${encodeURIComponent(id)}`, { method: "DELETE" });
    }
    comments = comments.filter(c => c.id !== id);
    lastSnapshot = JSON.stringify(comments);
    saveLocal();
    renderAll();
  }

  /* ---------- Anchor Detection & In-Document Highlighting ---------- */
  function findSectionAnchor(node) {
    const el = node && node.nodeType === 1 ? node : (node ? node.parentElement : null);
    const adr = el ? el.closest(".adr-card") : null;
    if (adr && adr.id) {
      const num = adr.querySelector(".adr-num")?.textContent?.trim() || "";
      const title = adr.querySelector(".adr-title")?.textContent?.trim() || adr.id;
      return { sectionId: adr.id, sectionTitle: `${num}: ${title}` };
    }
    const sec = el ? el.closest("section.doc-section") : null;
    if (sec && sec.id) {
      const h2 = sec.querySelector("h2")?.textContent?.trim() || sec.id;
      const kicker = sec.querySelector(".section-kicker")?.textContent?.trim() || "";
      return { sectionId: sec.id, sectionTitle: kicker ? `${kicker} · ${h2}` : h2 };
    }
    return { sectionId: "sec-overview", sectionTitle: "Hero / Document Overview" };
  }

  function clearMarks() {
    document.querySelectorAll("mark.fc-comment-mark").forEach(mark => {
      const parent = mark.parentNode;
      if (!parent) return;
      parent.replaceChild(document.createTextNode(mark.textContent), mark);
      parent.normalize();
    });
  }

  function highlightQuotedComments() {
    clearMarks();
    const openWithQuotes = comments.filter(c => c.status !== "resolved" && c.quote && c.quote.length >= 4);
    if (!openWithQuotes.length) return;

    openWithQuotes.forEach(c => {
      const root = document.getElementById(c.sectionId) || document.querySelector("main.main-content");
      if (!root) return;
      const needle = c.quote.trim();
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
        acceptNode(n) {
          if (!n.nodeValue || !n.nodeValue.trim()) return NodeFilter.FILTER_REJECT;
          const p = n.parentElement;
          if (!p || p.closest("script, style, svg, button, select, input, textarea, mark.fc-comment-mark, .term-tip-card")) {
            return NodeFilter.FILTER_REJECT;
          }
          return NodeFilter.FILTER_ACCEPT;
        }
      });

      let node;
      while ((node = walker.nextNode())) {
        const idx = node.nodeValue.indexOf(needle);
        if (idx >= 0) {
          const range = document.createRange();
          range.setStart(node, idx);
          range.setEnd(node, idx + needle.length);
          const mark = document.createElement("mark");
          mark.className = "fc-comment-mark";
          mark.dataset.commentId = c.id;
          mark.title = "Click to view comment thread";
          try {
            range.surroundContents(mark);
            mark.addEventListener("click", ev => {
              ev.stopPropagation();
              openDrawer();
              focusThread(c.id);
            });
          } catch (_) {}
          break;
        }
      }
    });
  }

  function jumpToAnchor(c) {
    const mark = document.querySelector(`mark.fc-comment-mark[data-comment-id="${CSS.escape(c.id)}"]`);
    if (mark) {
      mark.scrollIntoView({ behavior: "smooth", block: "center" });
      mark.classList.add("pulse");
      setTimeout(() => mark.classList.remove("pulse"), 1800);
      return;
    }
    const sec = document.getElementById(c.sectionId);
    if (sec) {
      if (sec.classList.contains("adr-card") && !sec.classList.contains("expanded")) {
        sec.classList.add("expanded");
      }
      sec.scrollIntoView({ behavior: "smooth", block: "start" });
      sec.classList.add("fc-section-flash");
      setTimeout(() => sec.classList.remove("fc-section-flash"), 1600);
    }
  }

  function focusThread(id) {
    const target = comments.find(c => c.id === id);
    if (target && target.status === "resolved" && activeFilter === "open") {
      activeFilter = "all";
      renderDrawer();
    }
    const card = document.querySelector(`.comment-thread[data-id="${CSS.escape(id)}"]`);
    if (card) {
      card.scrollIntoView({ behavior: "smooth", block: "center" });
      card.classList.add("highlight");
      setTimeout(() => card.classList.remove("highlight"), 1800);
    }
  }

  /* ---------- UI Injection (Selection Popover + Section Buttons + Drawer) ---------- */
  function injectSectionButtons() {
    document.querySelectorAll("section.doc-section .section-header").forEach(hdr => {
      if (hdr.querySelector(".section-comment-btn")) return;
      const sec = hdr.closest("section.doc-section");
      const h2 = hdr.querySelector("h2")?.textContent?.trim() || sec.id;
      const kicker = hdr.querySelector(".section-kicker")?.textContent?.trim() || "";
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "section-comment-btn";
      btn.dataset.secId = sec.id;
      btn.innerHTML = `💬 Comment`;
      btn.addEventListener("click", () => {
        openComposer({
          sectionId: sec.id,
          sectionTitle: kicker ? `${kicker} · ${h2}` : h2,
          quote: "",
          contextBefore: "",
          contextAfter: ""
        });
      });
      hdr.appendChild(btn);
    });
  }

  function updateSectionBadges() {
    const counts = {};
    comments.forEach(c => {
      if (c.status !== "resolved") {
        counts[c.sectionId] = (counts[c.sectionId] || 0) + 1;
      }
    });
    document.querySelectorAll(".section-comment-btn").forEach(btn => {
      const n = counts[btn.dataset.secId] || 0;
      btn.innerHTML = n > 0 ? `💬 ${n} Open` : `💬 Comment`;
      btn.classList.toggle("has-open", n > 0);
    });
  }

  function openDrawer() {
    drawerOpen = true;
    document.getElementById("comments-drawer")?.classList.add("open");
    document.getElementById("comments-backdrop")?.classList.add("open");
  }

  function closeDrawer() {
    drawerOpen = false;
    document.getElementById("comments-drawer")?.classList.remove("open");
    document.getElementById("comments-backdrop")?.classList.remove("open");
  }

  function openComposer(anchor) {
    draftAnchor = anchor;
    openDrawer();
    renderComposer();
    const ta = document.getElementById("comment-draft-text");
    if (ta) setTimeout(() => ta.focus(), 60);
  }

  function renderComposer() {
    const box = document.getElementById("comment-composer-box");
    if (!box) return;
    if (!draftAnchor) {
      box.innerHTML = `
        <div class="composer-hint">
          <strong>Tip:</strong> Highlight any sentence in the document or click <code>💬 Comment</code> on any section header to start a threaded review comment.
        </div>`;
      return;
    }
    box.innerHTML = `
      <form id="comment-draft-form" class="composer-card">
        <div class="composer-anchor">
          <span class="pill pill-math">${esc(draftAnchor.sectionTitle)}</span>
          <button type="button" id="composer-cancel" class="text-btn" title="Cancel draft">✕</button>
        </div>
        ${draftAnchor.quote ? `<blockquote class="composer-quote">“${esc(draftAnchor.quote)}”</blockquote>` : ""}
        <textarea id="comment-draft-text" rows="3" placeholder="Write your comment, question, or requested edit…" required></textarea>
        <div class="composer-actions">
          <button type="button" id="composer-cancel-2" class="btn">Cancel</button>
          <button type="submit" class="btn btn-primary">Post Comment</button>
        </div>
      </form>`;

    const cancel = () => { draftAnchor = null; renderComposer(); };
    document.getElementById("composer-cancel")?.addEventListener("click", cancel);
    document.getElementById("composer-cancel-2")?.addEventListener("click", cancel);
    document.getElementById("comment-draft-form")?.addEventListener("submit", async e => {
      e.preventDefault();
      const ta = document.getElementById("comment-draft-text");
      const text = ta ? ta.value : "";
      if (!text.trim()) return;
      const anchorCopy = draftAnchor;
      draftAnchor = null;
      await createComment(anchorCopy, text);
    });
  }

  function renderSyncStatus() {
    const badge = document.getElementById("comments-sync-pill");
    if (!badge) return;
    if (backendOnline) {
      badge.className = "pill pill-measured";
      badge.textContent = "● Live File Sync (Agent-Readable)";
      badge.title = "Comments persist directly to JSON on disk so Antigravity can read and reply live.";
    } else {
      badge.className = "pill pill-warn";
      badge.textContent = "○ Browser Storage (Use Copy for Agent)";
      badge.title = "Static mode: click 'Copy Open Comments' and paste into chat to ask Antigravity to reply/update.";
    }
  }

  function renderDrawer() {
    renderSyncStatus();
    renderComposer();

    const openCount = comments.filter(c => c.status !== "resolved").length;
    const resolvedCount = comments.filter(c => c.status === "resolved").length;

    const topBadge = document.getElementById("comments-open-badge");
    if (topBadge) {
      topBadge.textContent = String(openCount);
      topBadge.style.display = openCount > 0 ? "inline-flex" : "none";
    }

    document.querySelectorAll(".comment-filter-tab").forEach(btn => {
      const f = btn.dataset.filter;
      btn.classList.toggle("active", f === activeFilter);
      if (f === "open") btn.textContent = `Open (${openCount})`;
      if (f === "resolved") btn.textContent = `Resolved (${resolvedCount})`;
      if (f === "all") btn.textContent = `All (${comments.length})`;
    });

    const list = document.getElementById("comments-thread-list");
    if (!list) return;

    const visible = comments.filter(c => {
      if (activeFilter === "open") return c.status !== "resolved";
      if (activeFilter === "resolved") return c.status === "resolved";
      return true;
    });

    if (!visible.length) {
      list.innerHTML = `<div class="comments-empty">No ${activeFilter === "all" ? "" : activeFilter + " "}comments yet.</div>`;
      return;
    }

    list.innerHTML = visible.map(c => {
      const isRes = c.status === "resolved";
      const msgs = (c.messages || []).map(m => {
        const isAgent = m.author === "agent" || m.author === "antigravity";
        const actionTag = m.action ? `<span class="pill pill-measured" style="margin-left:6px;">${esc(m.action)}</span>` : "";
        return `
          <div class="thread-msg ${isAgent ? "msg-agent" : "msg-user"}">
            <div class="thread-msg-meta">
              <strong>${isAgent ? "Antigravity" : "You"}</strong>${actionTag}
              <span>${fmtTime(m.createdAt)}</span>
            </div>
            <div class="thread-msg-body">${esc(m.text).replace(/\n/g, "<br>")}</div>
          </div>`;
      }).join("");

      return `
        <article class="comment-thread ${isRes ? "resolved" : ""}" data-id="${esc(c.id)}">
          <div class="thread-head">
            <button type="button" class="thread-jump" data-jump="${esc(c.id)}" title="Jump to section/text">
              <span class="pill pill-neutral">${esc(c.sectionTitle)}</span>
              <span class="mono" style="font-size:0.7rem;color:var(--text-muted);">#${esc(c.id)}</span>
            </button>
            <div class="thread-head-actions">
              <button type="button" class="text-btn" data-toggle-status="${esc(c.id)}">${isRes ? "Reopen" : "Resolve"}</button>
              <button type="button" class="text-btn danger" data-delete="${esc(c.id)}" title="Delete thread">✕</button>
            </div>
          </div>
          ${c.quote ? `<blockquote class="thread-quote" data-jump="${esc(c.id)}">“${esc(c.quote)}”</blockquote>` : ""}
          <div class="thread-messages">${msgs}</div>
          <form class="thread-reply-form" data-reply-for="${esc(c.id)}">
            <input type="text" placeholder="Add a reply…" aria-label="Reply to comment" />
            <button type="submit" class="btn">Reply</button>
          </form>
        </article>`;
    }).join("");

    list.querySelectorAll("[data-jump]").forEach(el => {
      el.addEventListener("click", () => {
        const c = comments.find(x => x.id === el.dataset.jump);
        if (c) jumpToAnchor(c);
      });
    });

    list.querySelectorAll("[data-toggle-status]").forEach(btn => {
      btn.addEventListener("click", () => toggleStatus(btn.dataset.toggleStatus));
    });

    list.querySelectorAll("[data-delete]").forEach(btn => {
      btn.addEventListener("click", () => deleteThread(btn.dataset.delete));
    });

    list.querySelectorAll(".thread-reply-form").forEach(form => {
      form.addEventListener("submit", async e => {
        e.preventDefault();
        const inp = form.querySelector("input");
        if (!inp || !inp.value.trim()) return;
        const val = inp.value;
        inp.value = "";
        await addReply(form.dataset.replyFor, val);
      });
    });
  }

  function renderAll() {
    renderDrawer();
    updateSectionBadges();
    highlightQuotedComments();
  }

  /* ---------- Copy Open Comments as Clean Agent Prompt ---------- */
  function formatCommentsMarkdown() {
    const open = comments.filter(c => c.status !== "resolved");
    if (!open.length) return "No open review comments on the FormCoach System Design Document.";
    const lines = ["Please review and address these open comments on the FormCoach System Design Document:\n"];
    open.forEach((c, idx) => {
      lines.push(`### ${idx + 1}. [${c.id}] ${c.sectionTitle} (\`#${c.sectionId}\`)`);
      if (c.quote) lines.push(`> "${c.quote}"`);
      (c.messages || []).forEach(m => {
        const who = (m.author === "agent" || m.author === "antigravity") ? "Antigravity" : "User";
        lines.push(`- **${who}:** ${m.text}`);
      });
      lines.push("");
    });
    return lines.join("\n");
  }

  /* ---------- Text Selection Floating Popover ---------- */
  function initSelectionPopover() {
    const pop = document.createElement("button");
    pop.type = "button";
    pop.id = "selection-comment-pop";
    pop.className = "selection-comment-pop";
    pop.innerHTML = "💬 Add Comment";
    document.body.appendChild(pop);

    let pendingAnchor = null;

    function hidePop() {
      pop.classList.remove("visible");
      pendingAnchor = null;
    }

    function checkSelection() {
      const sel = window.getSelection();
      if (!sel || sel.isCollapsed || sel.rangeCount === 0) {
        hidePop();
        return;
      }
      const text = sel.toString().trim();
      if (text.length < 3 || text.length > 500) {
        hidePop();
        return;
      }
      const range = sel.getRangeAt(0);
      const main = document.querySelector("main.main-content");
      if (!main || !main.contains(range.commonAncestorContainer)) {
        hidePop();
        return;
      }
      const rect = range.getBoundingClientRect();
      if (!rect || (rect.width === 0 && rect.height === 0)) {
        hidePop();
        return;
      }

      const sec = findSectionAnchor(range.commonAncestorContainer);
      let ctxBefore = "", ctxAfter = "";
      if (range.startContainer.nodeType === 3) {
        ctxBefore = range.startContainer.nodeValue.slice(Math.max(0, range.startOffset - 40), range.startOffset);
      }
      if (range.endContainer.nodeType === 3) {
        ctxAfter = range.endContainer.nodeValue.slice(range.endOffset, range.endOffset + 40);
      }
      pendingAnchor = {
        sectionId: sec.sectionId,
        sectionTitle: sec.sectionTitle,
        quote: text,
        contextBefore: ctxBefore,
        contextAfter: ctxAfter
      };

      const top = Math.max(68, rect.top + window.scrollY - 42);
      const left = Math.min(window.innerWidth - 150, Math.max(12, rect.left + rect.width / 2 - 68));
      pop.style.top = `${top}px`;
      pop.style.left = `${left}px`;
      pop.classList.add("visible");
    }

    pop.addEventListener("mousedown", e => {
      e.preventDefault(); // Keep selection intact until click fires
    });

    pop.addEventListener("click", () => {
      if (pendingAnchor) {
        const anchor = pendingAnchor;
        window.getSelection()?.removeAllRanges();
        hidePop();
        openComposer(anchor);
      }
    });

    document.addEventListener("mouseup", () => setTimeout(checkSelection, 10));
    document.addEventListener("keyup", e => {
      if (e.shiftKey || e.key === "Shift") setTimeout(checkSelection, 10);
      if (e.key === "Escape") { hidePop(); closeDrawer(); }
    });
    document.addEventListener("mousedown", e => {
      if (e.target !== pop && !pop.contains(e.target)) hidePop();
    });
  }

  /* ---------- Bootstrap ---------- */
  function init() {
    injectSectionButtons();
    initSelectionPopover();

    document.getElementById("comments-toggle-btn")?.addEventListener("click", () => {
      if (drawerOpen) closeDrawer();
      else openDrawer();
    });
    document.getElementById("comments-close-btn")?.addEventListener("click", closeDrawer);
    document.getElementById("comments-backdrop")?.addEventListener("click", closeDrawer);

    document.querySelectorAll(".comment-filter-tab").forEach(btn => {
      btn.addEventListener("click", () => {
        activeFilter = btn.dataset.filter;
        renderDrawer();
      });
    });

    document.getElementById("comments-copy-btn")?.addEventListener("click", async () => {
      const md = formatCommentsMarkdown();
      const btn = document.getElementById("comments-copy-btn");
      try {
        await navigator.clipboard.writeText(md);
        if (btn) {
          const orig = btn.textContent;
          btn.textContent = "✓ Copied for Agent";
          setTimeout(() => { btn.textContent = orig; }, 1800);
        }
      } catch (_) {
        window.prompt("Copy open comments for Antigravity:", md);
      }
    });

    document.getElementById("comments-refresh-btn")?.addEventListener("click", () => fetchComments(false));

    document.getElementById("comments-export-btn")?.addEventListener("click", () => {
      const blob = new Blob([JSON.stringify({ schemaVersion: 1, comments }, null, 2)], { type: "application/json" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = "formcoach-design-comments.json";
      a.click();
      URL.revokeObjectURL(url);
    });

    fetchComments(false);
    // Live poll when backed by serve.py so agent replies appear automatically
    pollTimer = setInterval(() => {
      if (backendOnline && !document.hidden) fetchComments(true);
    }, 4000);
  }

  document.addEventListener("DOMContentLoaded", init);

  return {
    openComposer,
    openDrawer,
    closeDrawer,
    refresh: () => fetchComments(false),
    getComments: () => comments.slice()
  };
})();
