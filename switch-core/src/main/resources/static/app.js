"use strict";

(() => {
  const LIST_LIMIT = 50;
  const AUTO_REFRESH_MS = 5000;
  const SEARCH_DEBOUNCE_MS = 200;

  const state = {
    status: "",
    query: "",
    selectedTxnId: null,
    autoRefresh: false,
    autoRefreshTimer: null,
    searchTimer: null,
    listRequestSeq: 0,
    detailRequestSeq: 0,
  };

  const els = {
    brandLink: document.getElementById("brandLink"),
    searchForm: document.getElementById("searchForm"),
    searchInput: document.getElementById("txnSearchInput"),
    clearSearchBtn: document.getElementById("clearSearchBtn"),
    autoRefreshBtn: document.getElementById("autoRefreshBtn"),
    autoRefreshLabel: document.getElementById("autoRefreshLabel"),
    refreshBtn: document.getElementById("refreshBtn"),
    alertBanner: document.getElementById("alertBanner"),
    kpiTotal: document.getElementById("kpiTotal"),
    kpiCompleted: document.getElementById("kpiCompleted"),
    kpiPending: document.getElementById("kpiPending"),
    kpiFailed: document.getElementById("kpiFailed"),
    kpiCards: Array.from(document.querySelectorAll(".kpi-card")),
    filterPills: Array.from(document.querySelectorAll(".filter-pills .pill")),
    resultMeta: document.getElementById("resultMeta"),
    lastUpdated: document.getElementById("lastUpdated"),
    tableBody: document.getElementById("txnTableBody"),
    detailPanel: document.getElementById("detailPanel"),
    partnersMeta: document.getElementById("partnersMeta"),
    pspCount: document.getElementById("pspCount"),
    cbsCount: document.getElementById("cbsCount"),
    pspList: document.getElementById("pspList"),
    cbsList: document.getElementById("cbsList"),
  };

  function el(tag, attrs, ...children) {
    const node = document.createElement(tag);
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === null || value === undefined || value === false) {
          continue;
        }
        if (key === "className") {
          node.className = value;
        } else if (key === "text") {
          node.textContent = String(value);
        } else if (key.startsWith("on") && typeof value === "function") {
          node.addEventListener(key.slice(2).toLowerCase(), value);
        } else {
          node.setAttribute(key, value === true ? "" : String(value));
        }
      }
    }
    for (const child of children) {
      if (child === null || child === undefined || child === false) {
        continue;
      }
      node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
    return node;
  }

  function formatIndianGrouping(integerDigits) {
    if (integerDigits.length <= 3) {
      return integerDigits;
    }
    const lastThree = integerDigits.slice(-3);
    const prefix = integerDigits.slice(0, -3).replace(/\B(?=(\d{2})+(?!\d))/g, ",");
    return `${prefix},${lastThree}`;
  }

  function formatAmount(amountPaise, currency) {
    const raw = BigInt(amountPaise ?? 0);
    const negative = raw < 0n;
    const abs = negative ? -raw : raw;
    const rupees = abs / 100n;
    const paise = abs % 100n;
    const grouped = formatIndianGrouping(rupees.toString());
    const sign = negative ? "-" : "";
    const decimals = paise.toString().padStart(2, "0");
    if (!currency || currency === "INR") {
      return `${sign}₹${grouped}.${decimals}`;
    }
    return `${sign}${currency} ${grouped}.${decimals}`;
  }

  function formatTime(iso) {
    if (!iso) {
      return "—";
    }
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) {
      return String(iso);
    }
    return date.toLocaleString(undefined, {
      month: "short",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
      hour12: false,
    });
  }

  function formatClock(date) {
    return date.toLocaleTimeString(undefined, {
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
      hour12: false,
    });
  }

  function statusBadgeClass(status) {
    switch (status) {
      case "COMPLETED":
      case "SUCCESS":
      case "ACTIVE":
        return "badge badge-completed";
      case "PENDING":
        return "badge badge-pending";
      case "FAILED":
      case "SUSPENDED":
        return "badge badge-failed";
      case "TIMEOUT":
        return "badge badge-timeout";
      case "ERROR":
        return "badge badge-error";
      default:
        return "badge badge-neutral";
    }
  }

  function hopOutcomeClass(outcome) {
    switch (outcome) {
      case "SUCCESS":
        return "outcome-success";
      case "FAILED":
        return "outcome-failed";
      case "TIMEOUT":
        return "outcome-timeout";
      case "ERROR":
        return "outcome-error";
      default:
        return "";
    }
  }

  function showAlert(message, isNotFound = false) {
    els.alertBanner.replaceChildren(
      el("span", { text: message }),
      el("button", {
        type: "button",
        className: "copy-btn",
        text: "Dismiss",
        onClick: hideAlert,
      })
    );
    els.alertBanner.classList.toggle("is-not-found", isNotFound);
    els.alertBanner.hidden = false;
  }

  function hideAlert() {
    els.alertBanner.hidden = true;
    els.alertBanner.replaceChildren();
  }

  function makeCopyButton(value, label = "Copy") {
    const btn = el("button", {
      type: "button",
      className: "copy-btn",
      text: label,
      title: `Copy ${value}`,
    });
    btn.addEventListener("click", async (event) => {
      event.stopPropagation();
      try {
        await navigator.clipboard.writeText(String(value));
        btn.textContent = "Copied";
        btn.classList.add("is-copied");
        setTimeout(() => {
          btn.textContent = label;
          btn.classList.remove("is-copied");
        }, 1200);
      } catch {
        btn.textContent = "Failed";
        setTimeout(() => {
          btn.textContent = label;
        }, 1200);
      }
    });
    return btn;
  }

  function syncUrlTxnId(txnId) {
    const url = new URL(window.location.href);
    if (txnId) {
      url.searchParams.set("txnId", txnId);
    } else {
      url.searchParams.delete("txnId");
    }
    window.history.replaceState({}, "", url);
  }

  function updateStatusSelectionUI() {
    for (const card of els.kpiCards) {
      card.classList.toggle("is-active", card.dataset.status === state.status);
    }
    for (const pill of els.filterPills) {
      const active = pill.dataset.status === state.status;
      pill.classList.toggle("is-active", active);
      pill.setAttribute("aria-selected", String(active));
    }
  }

  function updateClearBtn() {
    els.clearSearchBtn.hidden = els.searchInput.value.length === 0;
  }

  function renderSummary(summary) {
    els.kpiTotal.textContent = String(summary.total ?? 0);
    els.kpiCompleted.textContent = String(summary.completed ?? 0);
    els.kpiPending.textContent = String(summary.pending ?? 0);
    els.kpiFailed.textContent = String(summary.failed ?? 0);
  }

  function renderTable(transactions) {
    if (!transactions.length) {
      const hasFilter = Boolean(state.status || state.query.trim());
      els.tableBody.replaceChildren(
        el(
          "tr",
          null,
          el("td", {
            colSpan: 7,
            className: "table-empty",
            text: hasFilter
              ? "No transactions match the current filter."
              : "No transactions recorded yet.",
          })
        )
      );
      return;
    }

    const rows = transactions.map((txn) => {
      const isSelected = state.selectedTxnId === txn.txnId;
      const row = el(
        "tr",
        {
          className: `txn-row${isSelected ? " is-selected" : ""}`,
          tabindex: 0,
          onClick: () => inspectTransaction(txn.txnId),
          onKeydown: (event) => {
            if (event.key === "Enter" || event.key === " ") {
              event.preventDefault();
              inspectTransaction(txn.txnId);
            }
          },
        },
        el("td", { className: "txn-id-cell", text: txn.txnId }),
        el("td", { className: "mono", text: txn.rrn }),
        el(
          "td",
          null,
          el(
            "span",
            { className: "parties-cell" },
            el("span", { text: txn.payerVpa }),
            el("span", { className: "parties-arrow", text: "→", "aria-hidden": "true" }),
            el("span", { text: txn.payeeVpa })
          )
        ),
        el("td", { className: "num mono", text: formatAmount(txn.amountPaise, txn.currency) }),
        el(
          "td",
          null,
          el(
            "div",
            { className: "state-stack" },
            el("span", { className: statusBadgeClass(txn.status), text: txn.status }),
            el("span", { className: "detailed-state", text: txn.detailedState })
          )
        ),
        el("td", null, el("span", { className: "badge badge-neutral", text: txn.responseCode || "—" })),
        el("td", { className: "mono", title: txn.createdAt || "", text: formatTime(txn.createdAt) })
      );
      return row;
    });

    els.tableBody.replaceChildren(...rows);
  }

  function makeMetaItem(label, value, mono = false, title = null) {
    return el(
      "div",
      { className: "meta-item" },
      el("span", { className: "meta-label", text: label }),
      el("span", {
        className: `meta-value${mono ? " mono" : ""}`,
        title: title || undefined,
        text: value ?? "—",
      })
    );
  }

  function renderPartyCard(role, vpa, name, accountNumber, ifsc, resolved) {
    const body = resolved
      ? el(
          "div",
          { className: "party-fields" },
          makeMetaItem("Holder Name", name || "—"),
          makeMetaItem("IFSC", ifsc || "—", true),
          makeMetaItem("Account", accountNumber || "—", true)
        )
      : el("div", {
          className: "muted-note",
          text: "Not resolved (transaction stopped before VPA resolution completed).",
        });

    return el(
      "div",
      { className: "party-card" },
      el(
        "div",
        { className: "party-card-header" },
        el("span", { text: role }),
        resolved ? el("span", { className: "badge badge-completed", text: "Resolved" }) : el("span", { className: "badge badge-neutral", text: "Unresolved" })
      ),
      el("div", { className: "party-vpa", text: vpa }),
      body
    );
  }

  function makeKvRow(label, value, mono = false, title = null) {
    return [
      el("dt", { text: label }),
      el("dd", {
        className: mono ? "mono" : undefined,
        title: title || undefined,
        text: value ?? "—",
      }),
    ];
  }

  function renderHopsTimeline(hops) {
    if (!hops || hops.length === 0) {
      return el(
        "div",
        { className: "hops-section" },
        el(
          "div",
          { className: "hops-header" },
          el("h3", { text: "Downstream Hops" }),
          el("span", { className: "hops-summary", text: "0 hops" })
        ),
        el("div", {
          className: "hops-empty",
          text: "No outbound PSP or CBS calls were recorded for this transaction.",
        })
      );
    }

    const totalLatency = hops.reduce((sum, hop) => sum + Number(hop.latencyMs || 0), 0);
    const maxLatency = Math.max(1, ...hops.map((hop) => Number(hop.latencyMs || 0)));

    const items = hops.map((hop, index) => {
      const outcomeCls = hopOutcomeClass(hop.outcome);
      const widthPct = Math.max(4, Math.round((Number(hop.latencyMs || 0) / maxLatency) * 100));

      return el(
        "li",
        { className: "hop-item" },
        el(
          "div",
          { className: "hop-rail", "aria-hidden": "true" },
          el("span", { className: `hop-step ${outcomeCls}`, text: String(index + 1) }),
          el("span", { className: "hop-line" })
        ),
        el(
          "div",
          { className: "hop-card" },
          el(
            "div",
            { className: "hop-card-top" },
            el(
              "div",
              { className: "hop-left" },
              el("span", { className: "hop-type", text: hop.hop }),
              el("span", { className: "hop-participant", text: hop.targetParticipant }),
              el("span", { className: statusBadgeClass(hop.outcome), text: hop.outcome }),
              el("span", {
                className: "badge badge-neutral",
                text: hop.httpStatus !== null && hop.httpStatus !== undefined ? `HTTP ${hop.httpStatus}` : "NO HTTP",
              }),
              hop.responseCode ? el("span", { className: "badge badge-neutral", text: hop.responseCode }) : null
            ),
            el(
              "div",
              { className: "hop-right" },
              el("span", { className: "hop-latency", text: `${hop.latencyMs} ms` })
            )
          ),
          el(
            "div",
            { className: "hop-url-row" },
            el("span", { className: "hop-url", text: `POST ${hop.targetUrl}` }),
            el("span", { className: "mono", title: hop.createdAt || "", text: formatTime(hop.createdAt) })
          ),
          el(
            "div",
            { className: "latency-track", "aria-hidden": "true" },
            el("div", { className: `latency-fill ${outcomeCls}`, style: `width: ${widthPct}%` })
          )
        )
      );
    });

    return el(
      "div",
      { className: "hops-section" },
      el(
        "div",
        { className: "hops-header" },
        el("h3", { text: "Downstream Hops" }),
        el("span", {
          className: "hops-summary",
          text: `${hops.length} ${hops.length === 1 ? "hop" : "hops"} · ${totalLatency} ms total`,
        })
      ),
      el("ol", { className: "hop-timeline" }, ...items)
    );
  }

  function renderDetail(txn) {
    const payeeResolved = Boolean(txn.payeeAccountNumber || txn.payeeIfsc || txn.payeeName);

    const header = el(
      "div",
      { className: "detail-header" },
      el(
        "div",
        { className: "detail-title-group" },
        el(
          "div",
          { className: "detail-id-row" },
          el("span", { className: "detail-txn-id", text: txn.txnId }),
          makeCopyButton(txn.txnId, "Copy ID"),
          el("span", { className: statusBadgeClass(txn.status), text: txn.status }),
          el("span", { className: "badge badge-neutral", text: txn.detailedState })
        ),
        el(
          "div",
          { className: "detail-sub-row" },
          el("span", { text: "RRN:" }),
          el("span", { className: "mono", text: txn.rrn }),
          makeCopyButton(txn.rrn, "Copy RRN")
        )
      ),
      el(
        "div",
        { className: "detail-right" },
        el(
          "div",
          { className: "detail-amount" },
          el("div", { className: "detail-amount-value", text: formatAmount(txn.amountPaise, txn.currency) }),
          el("div", { className: "detail-amount-meta", text: `${txn.currency} · ${txn.amountPaise} paise` })
        ),
        el("button", {
          type: "button",
          className: "btn btn-secondary",
          text: "Close",
          onClick: closeDetail,
        })
      )
    );

    const responseStrip = el(
      "div",
      { className: "detail-response-strip" },
      el(
        "div",
        { className: "hop-left" },
        el("span", { className: "response-code-pill", text: txn.responseCode || "—" }),
        el("span", { text: txn.responseMessage || "No response message recorded" })
      ),
      txn.note ? el("span", { className: "muted-note", text: `Note: ${txn.note}` }) : null
    );

    const metaGrid = el(
      "div",
      { className: "detail-meta-grid" },
      makeMetaItem("Created", formatTime(txn.createdAt), true, txn.createdAt),
      makeMetaItem("Updated", formatTime(txn.updatedAt), true, txn.updatedAt),
      makeMetaItem("Version", String(txn.version ?? 0), true),
      makeMetaItem("Status Checks", String(txn.statusCheckAttempts ?? 0), true)
    );

    const parties = el(
      "div",
      { className: "party-flow" },
      renderPartyCard("Payer (Remitter)", txn.payerVpa, txn.payerName, txn.payerAccountNumber, txn.payerIfsc, true),
      el("div", { className: "party-arrow", text: "→", "aria-hidden": "true" }),
      renderPartyCard("Payee (Beneficiary)", txn.payeeVpa, txn.payeeName, txn.payeeAccountNumber, txn.payeeIfsc, payeeResolved)
    );

    const cbsCard = el(
      "div",
      { className: "subcard" },
      el("div", { className: "subcard-title" }, el("span", { text: "CBS References" })),
      el(
        "dl",
        { className: "kv-list" },
        ...makeKvRow("Debit Ref", txn.debitCbsRefId || "—", true),
        ...makeKvRow("Credit Ref", txn.creditCbsRefId || "—", true),
        ...makeKvRow("Reversal Ref", txn.reversalCbsRefId || "—", true),
        ...makeKvRow("Status Checks", String(txn.statusCheckAttempts ?? 0), true),
        ...makeKvRow(
          "Next Status Check",
          txn.nextStatusCheckAt ? formatTime(txn.nextStatusCheckAt) : "—",
          true,
          txn.nextStatusCheckAt || null
        )
      )
    );

    const reversalCard = el(
      "div",
      { className: "subcard" },
      el(
        "div",
        { className: "subcard-title" },
        el("span", { text: "Reversal" }),
        el("span", {
          className:
            txn.reversalStatus === "SUCCESS"
              ? "badge badge-completed"
              : txn.reversalStatus === "PENDING"
                ? "badge badge-pending"
                : txn.reversalStatus === "FAILED"
                  ? "badge badge-failed"
                  : "badge badge-neutral",
          text: txn.reversalStatus || "NOT_REQUIRED",
        })
      ),
      el(
        "dl",
        { className: "kv-list" },
        ...makeKvRow("Attempts", String(txn.reversalAttempts ?? 0), true),
        ...makeKvRow("Reason", txn.reversalReason || "—", false),
        ...makeKvRow(
          "Next Retry",
          txn.nextReversalRetryAt ? formatTime(txn.nextReversalRetryAt) : "—",
          true,
          txn.nextReversalRetryAt || null
        )
      )
    );

    const body = el(
      "div",
      { className: "detail-body" },
      responseStrip,
      metaGrid,
      parties,
      el("div", { className: "two-col" }, cbsCard, reversalCard),
      renderHopsTimeline(txn.hops)
    );

    els.detailPanel.replaceChildren(header, body);
    els.detailPanel.hidden = false;
  }

  function closeDetail() {
    state.selectedTxnId = null;
    els.detailPanel.hidden = true;
    els.detailPanel.replaceChildren();
    syncUrlTxnId(null);
    for (const row of els.tableBody.querySelectorAll(".txn-row.is-selected")) {
      row.classList.remove("is-selected");
    }
  }

  async function fetchTransactions() {
    const seq = ++state.listRequestSeq;
    const params = new URLSearchParams();
    params.set("limit", String(LIST_LIMIT));
    if (state.status) {
      params.set("status", state.status);
    }
    const trimmed = state.query.trim();
    if (trimmed) {
      params.set("q", trimmed);
    }

    try {
      const response = await fetch(`/api/dashboard/transactions?${params.toString()}`, {
        headers: { Accept: "application/json" },
      });
      if (seq !== state.listRequestSeq) {
        return;
      }
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
      }
      const data = await response.json();
      if (!els.alertBanner.classList.contains("is-not-found")) {
        hideAlert();
      }
      renderSummary(data.summary || {});
      const list = Array.isArray(data.transactions) ? data.transactions : [];
      renderTable(list);

      const parts = [`Showing ${list.length} ${list.length === 1 ? "txn" : "txns"}`];
      if (trimmed) {
        parts.push(`matching "${trimmed}"`);
      }
      els.resultMeta.textContent = parts.join(" ");
      els.lastUpdated.textContent = `Updated ${formatClock(new Date())}`;
    } catch (error) {
      if (seq !== state.listRequestSeq) {
        return;
      }
      els.resultMeta.textContent = "Failed to load";
      showAlert(`Could not load transactions (${error.message}).`);
    }
  }

  async function inspectTransaction(txnId, { updateUrl = true, scrollIntoView = false } = {}) {
    const trimmed = String(txnId || "").trim();
    if (!trimmed) {
      showAlert("Enter a txnId to inspect.", true);
      return;
    }

    const seq = ++state.detailRequestSeq;
    try {
      const response = await fetch(`/api/dashboard/transactions/${encodeURIComponent(trimmed)}`, {
        headers: { Accept: "application/json" },
      });
      if (seq !== state.detailRequestSeq) {
        return;
      }

      if (response.status === 404) {
        const body = await response.json().catch(() => null);
        const code = body?.responseCode || "U04";
        closeDetail();
        showAlert(`Transaction "${trimmed}" not found (${code}).`, true);
        return;
      }
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
      }

      const txn = await response.json();
      hideAlert();
      state.selectedTxnId = txn.txnId;
      renderDetail(txn);
      if (updateUrl) {
        syncUrlTxnId(txn.txnId);
      }
      for (const row of els.tableBody.querySelectorAll(".txn-row")) {
        const idCell = row.querySelector(".txn-id-cell");
        row.classList.toggle("is-selected", Boolean(idCell && idCell.textContent === txn.txnId));
      }
      if (scrollIntoView) {
        els.detailPanel.scrollIntoView({ behavior: "smooth", block: "start" });
      }
    } catch (error) {
      if (seq !== state.detailRequestSeq) {
        return;
      }
      showAlert(`Could not load transaction "${trimmed}" (${error.message}).`);
    }
  }

  function setStatusFilter(newStatus) {
    state.status = newStatus || "";
    updateStatusSelectionUI();
    fetchTransactions();
    fetchParticipants();
  }

  function renderPartnerList(container, items, labelFn, emptyMessage) {
    if (!items.length) {
      container.replaceChildren(el("div", { className: "muted-note", text: emptyMessage }));
      return;
    }
    const nodes = items.map((item) =>
      el(
        "div",
        { className: "partner-item" },
        el(
          "div",
          { className: "partner-item-top" },
          el("span", { className: "partner-id", text: labelFn(item) }),
          el("span", { className: statusBadgeClass(item.status), text: item.status })
        ),
        el(
          "div",
          { className: "partner-item-meta" },
          el("span", { className: "partner-url", text: item.baseUrl }),
          el("span", {
            className: "partner-timeouts",
            title: "Connect / Read timeout",
            text: `conn ${item.connectTimeoutMs}ms · read ${item.readTimeoutMs}ms`,
          })
        )
      )
    );
    container.replaceChildren(...nodes);
  }

  async function fetchParticipants() {
    try {
      const response = await fetch("/api/dashboard/participants", {
        headers: { Accept: "application/json" },
      });
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
      }
      const data = await response.json();
      const psps = Array.isArray(data.psps) ? data.psps : [];
      const banks = Array.isArray(data.banks) ? data.banks : [];

      els.pspCount.textContent = String(psps.length);
      els.cbsCount.textContent = String(banks.length);
      const activePsps = psps.filter((p) => p.status === "ACTIVE").length;
      const activeBanks = banks.filter((b) => b.status === "ACTIVE").length;
      els.partnersMeta.textContent = `${activePsps}/${psps.length} PSPs active · ${activeBanks}/${banks.length} CBS active`;

      renderPartnerList(els.pspList, psps, (p) => `@${p.handle}`, "No PSPs configured.");
      renderPartnerList(els.cbsList, banks, (b) => b.bankCode, "No CBS banks configured.");
    } catch (error) {
      els.partnersMeta.textContent = "Failed to load";
      els.pspList.replaceChildren(el("div", { className: "muted-note", text: `Error: ${error.message}` }));
      els.cbsList.replaceChildren(el("div", { className: "muted-note", text: `Error: ${error.message}` }));
    }
  }

  function refreshAll() {
    fetchTransactions();
    fetchParticipants();
    if (state.selectedTxnId) {
      inspectTransaction(state.selectedTxnId, { updateUrl: false, scrollIntoView: false });
    }
  }

  function toggleAutoRefresh() {
    state.autoRefresh = !state.autoRefresh;
    els.autoRefreshBtn.classList.toggle("is-on", state.autoRefresh);
    els.autoRefreshBtn.setAttribute("aria-pressed", String(state.autoRefresh));
    els.autoRefreshLabel.textContent = state.autoRefresh ? "Auto: 5s" : "Auto: Off";

    if (state.autoRefreshTimer) {
      clearInterval(state.autoRefreshTimer);
      state.autoRefreshTimer = null;
    }
    if (state.autoRefresh) {
      state.autoRefreshTimer = setInterval(refreshAll, AUTO_REFRESH_MS);
    }
  }

  function wireEvents() {
    els.searchForm.addEventListener("submit", (event) => {
      event.preventDefault();
      clearTimeout(state.searchTimer);
      const raw = els.searchInput.value.trim();
      state.query = raw;
      fetchTransactions();
      if (raw) {
        inspectTransaction(raw, { updateUrl: true, scrollIntoView: true });
      }
    });

    els.searchInput.addEventListener("input", () => {
      updateClearBtn();
      clearTimeout(state.searchTimer);
      state.searchTimer = setTimeout(() => {
        state.query = els.searchInput.value;
        fetchTransactions();
      }, SEARCH_DEBOUNCE_MS);
    });

    els.clearSearchBtn.addEventListener("click", () => {
      clearTimeout(state.searchTimer);
      els.searchInput.value = "";
      state.query = "";
      updateClearBtn();
      hideAlert();
      fetchTransactions();
      els.searchInput.focus();
    });

    els.autoRefreshBtn.addEventListener("click", toggleAutoRefresh);
    els.refreshBtn.addEventListener("click", () => {
      hideAlert();
      refreshAll();
    });

    els.brandLink.addEventListener("click", (event) => {
      event.preventDefault();
      els.searchInput.value = "";
      state.query = "";
      state.status = "";
      updateClearBtn();
      updateStatusSelectionUI();
      hideAlert();
      closeDetail();
      fetchTransactions();
    });

    for (const card of els.kpiCards) {
      card.addEventListener("click", () => setStatusFilter(card.dataset.status));
    }
    for (const pill of els.filterPills) {
      pill.addEventListener("click", () => setStatusFilter(pill.dataset.status));
    }

    document.addEventListener("keydown", (event) => {
      if (event.key === "/" && document.activeElement !== els.searchInput && !event.ctrlKey && !event.metaKey) {
        event.preventDefault();
        els.searchInput.focus();
        els.searchInput.select();
      } else if (event.key === "Escape" && state.selectedTxnId && document.activeElement !== els.searchInput) {
        closeDetail();
      }
    });
  }

  function init() {
    wireEvents();
    const params = new URLSearchParams(window.location.search);
    const initialTxnId = params.get("txnId");
    if (initialTxnId && initialTxnId.trim()) {
      const trimmed = initialTxnId.trim();
      els.searchInput.value = trimmed;
      state.query = trimmed;
      updateClearBtn();
      inspectTransaction(trimmed, { updateUrl: false, scrollIntoView: false });
    }
    fetchTransactions();
    fetchParticipants();
  }

  init();
})();
