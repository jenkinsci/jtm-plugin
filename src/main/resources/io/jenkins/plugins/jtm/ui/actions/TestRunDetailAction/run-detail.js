/* global crumb, dialog, notificationBar */
(function () {
  "use strict";

  const initRunDetail = () => {
  const cfg = document.getElementById("jtm-run-detail-config");
  const jtmCurrentUserId = cfg && cfg.getAttribute("data-current-user-id") ? cfg.getAttribute("data-current-user-id") : "";

  function collectFormBody(form) {
    const body = new URLSearchParams();
    const fd = new FormData(form);
    fd.forEach((value, key) => {
      body.append(key, value);
    });
    return body;
  }

  function submitStepFormAjax(form, changedSel) {
    const body = new URLSearchParams();
    form.querySelectorAll('input[type="hidden"]').forEach((inp) => {
      if (inp.name) {
        body.append(inp.name, inp.value || "");
      }
    });
    body.set("stepIndex", changedSel.getAttribute("data-step-index") || "0");
    body.set("stepStatus", changedSel.value || "NOT_RUN");
    const idx = changedSel.getAttribute("data-step-index") || "0";
    const ta = form.querySelector('textarea.jtm-step-comment[data-step-index="' + idx + '"]');
    if (ta) {
      body.set("stepComment", ta.value);
    }
    const url = form.getAttribute("data-step-save-url") || form.action;
    return fetch(url, {
      method: "POST",
      headers: crumb.wrap({
        "Content-Type": "application/x-www-form-urlencoded",
        "X-Requested-With": "XMLHttpRequest",
      }),
      body: body.toString(),
    }).then((rsp) => {
      if (!rsp.ok) {
        throw new Error("step save failed: " + rsp.status);
      }
      return rsp.json();
    }).then((parsed) => {
      if (parsed && parsed.ok === true) {
        return;
      }
      throw new Error("step save returned non-ok payload");
    });
  }

  function aggregateRowStatus(row) {
    const statuses = Array.prototype.map.call(
      row.querySelectorAll('details.jtm-step-details select[name="stepStatus"]'),
      (s) => s.value
    );
    if (statuses.length === 0) {
      return null;
    }
    if (statuses.indexOf("FAILED") >= 0) {
      return "FAILED";
    }
    if (statuses.indexOf("BLOCKED") >= 0) {
      return "BLOCKED";
    }
    if (statuses.indexOf("NOT_RUN") >= 0) {
      return "PENDING";
    }
    if (statuses.indexOf("FALSE_POSITIVE") >= 0) {
      return "FALSE_POSITIVE";
    }
    const allPassed = statuses.every((s) => s === "PASSED");
    return allPassed ? "PASSED" : "PENDING";
  }

  /** Readable badge texts; values and CSS classes stay the enum names. */
  const STATUS_LABELS = {
    PASSED: "Passed",
    FAILED: "Failed",
    BLOCKED: "Blocked",
    SKIPPED: "Skipped",
    PENDING: "Pending",
    FALSE_POSITIVE: "False positive",
  };

  function setCurrentBadge(row, status) {
    if (!status) {
      return;
    }
    const cell = row.querySelector("td:nth-child(2)");
    if (!cell) {
      return;
    }
    cell.innerHTML = '<span class="jtm-badge jtm-badge--label jtm-res--' + status + '">' + (STATUS_LABELS[status] || status) + "</span>";
  }

  /**
   * The analysis fields of a FAILED / BLOCKED result are rendered on the server.
   * When a row becomes (or stops being) a failure, reload the page so they appear
   * (or disappear) at once. Returns true if the page is reloading.
   */
  function reloadIfAnalysisChanged(row, status) {
    if (!status) {
      return false;
    }
    const failure = status === "FAILED" || status === "BLOCKED";
    const shown = row.querySelector(".jtm-case-triage") !== null;
    if (failure === shown) {
      return false;
    }
    const caseId = row.getAttribute("data-case-id");
    const steps = row.querySelector("details.jtm-step-details");
    if (caseId && steps && steps.open) {
      localStorage.setItem("jtm-open-step-case", caseId);
    }
    window.location.reload();
    return true;
  }

  function postAutosaveForm(form) {
    const method = (form.method || "POST").toUpperCase();
    return fetch(form.action, {
      method,
      headers: crumb.wrap({
        "Content-Type": "application/x-www-form-urlencoded",
      }),
      body: collectFormBody(form).toString(),
    });
  }

  document.querySelectorAll(".jtm-autosave-form").forEach((form) => {
    form.querySelectorAll("select").forEach((sel) => {
      sel.addEventListener("change", () => {
        if (form.dataset.saving === "1") {
          return;
        }
        if (form.dataset.formKind === "steps") {
          if (jtmCurrentUserId) {
            const rowForAssign = form.closest("tr.jtm-case-row");
            if (rowForAssign) {
              const assigneeSel = rowForAssign.querySelector('form[data-form-kind="result"] select[name="assignedTo"]');
              if (assigneeSel) {
                assigneeSel.value = jtmCurrentUserId;
              }
              const hidden = rowForAssign.querySelector("input.jtm-step-assigned-hidden");
              if (hidden) {
                hidden.value = jtmCurrentUserId;
              }
            }
          }
          form.dataset.saving = "1";
          window.setTimeout(() => {
            submitStepFormAjax(form, sel).then(() => {
              form.dataset.saving = "0";
              const row = form.closest("tr.jtm-case-row");
              if (!row) {
                return;
              }
              const overall = aggregateRowStatus(row);
              if (reloadIfAnalysisChanged(row, overall)) {
                return;
              }
              setCurrentBadge(row, overall);
              const rs = row.querySelector('form[data-form-kind="result"] select[name="resultStatus"]');
              if (rs && overall && rs.value !== overall) {
                rs.value = overall;
              }
            }).catch(() => {
              form.dataset.saving = "0";
              notificationBar.show("Step status could not be saved. Please retry.", notificationBar.ERROR);
            });
          }, 0);
          return;
        }
        form.dataset.saving = "1";
        postAutosaveForm(form).then((rsp) => {
          form.dataset.saving = "0";
          if (rsp.status !== 200 && rsp.status !== 302 && rsp.status !== 0) {
            const failCaseId = form.getAttribute("data-case-id");
            if (failCaseId) {
              localStorage.setItem("jtm-open-step-case", failCaseId);
            }
            form.submit();
            return;
          }
          const row = form.closest("tr.jtm-case-row");
          if (!row) {
            return;
          }
          if (form.dataset.formKind === "steps") {
            const overall = aggregateRowStatus(row);
            setCurrentBadge(row, overall);
            const rs = row.querySelector('form[data-form-kind="result"] select[name="resultStatus"]');
            if (rs && overall && rs.value !== overall) {
              rs.value = overall;
            }
          } else if (form.dataset.formKind === "result") {
            const selected = form.querySelector('select[name="resultStatus"]');
            const status = selected ? selected.value : null;
            if (reloadIfAnalysisChanged(row, status)) {
              return;
            }
            setCurrentBadge(row, status);
          }
        }).catch(() => {
          form.dataset.saving = "0";
          const errCaseId = form.getAttribute("data-case-id");
          if (errCaseId) {
            localStorage.setItem("jtm-open-step-case", errCaseId);
          }
          form.submit();
        });
      });
    });
    form.querySelectorAll("textarea.jtm-case-comment").forEach((ta) => {
      ta.addEventListener("blur", () => {
        if (form.dataset.formKind !== "result") {
          return;
        }
        if (form.dataset.saving === "1") {
          return;
        }
        form.dataset.saving = "1";
        postAutosaveForm(form).then((rsp) => {
          form.dataset.saving = "0";
          if (rsp.status !== 200 && rsp.status !== 302 && rsp.status !== 0) {
            const failCaseId = form.getAttribute("data-case-id");
            if (failCaseId) {
              localStorage.setItem("jtm-open-step-case", failCaseId);
            }
            form.submit();
            return;
          }
          const row = form.closest("tr.jtm-case-row");
          if (!row) {
            return;
          }
          const selected = form.querySelector('select[name="resultStatus"]');
          setCurrentBadge(row, selected ? selected.value : null);
        }).catch(() => {
          form.dataset.saving = "0";
          const errCaseId = form.getAttribute("data-case-id");
          if (errCaseId) {
            localStorage.setItem("jtm-open-step-case", errCaseId);
          }
          form.submit();
        });
      });
    });
    form.querySelectorAll("textarea.jtm-step-comment").forEach((ta) => {
      ta.addEventListener("blur", () => {
        if (form.dataset.formKind !== "steps") {
          return;
        }
        if (form.dataset.saving === "1") {
          return;
        }
        const idx = ta.getAttribute("data-step-index");
        const stepSel = form.querySelector('select[name="stepStatus"][data-step-index="' + idx + '"]');
        if (!stepSel) {
          return;
        }
        form.dataset.saving = "1";
        window.setTimeout(() => {
          submitStepFormAjax(form, stepSel).then(() => {
            form.dataset.saving = "0";
            const row = form.closest("tr.jtm-case-row");
            if (!row) {
              return;
            }
            const overall = aggregateRowStatus(row);
            setCurrentBadge(row, overall);
            const rs = row.querySelector('form[data-form-kind="result"] select[name="resultStatus"]');
            if (rs && overall && rs.value !== overall) {
              rs.value = overall;
            }
          }).catch(() => {
            form.dataset.saving = "0";
            notificationBar.show("Step comment could not be saved. Please retry.", notificationBar.ERROR);
          });
        }, 0);
      });
    });
  });

  const reopenCase = localStorage.getItem("jtm-open-step-case");
  if (reopenCase) {
    const row = document.querySelector('tr.jtm-case-row[data-case-id="' + reopenCase + '"]');
    if (row) {
      const det = row.querySelector("details.jtm-step-details");
      if (det) {
        det.open = true;
      }
    }
    localStorage.removeItem("jtm-open-step-case");
  }

  const all = document.getElementById("jtm-linked-pick-all");
  if (all) {
    all.addEventListener("change", () => {
      document.querySelectorAll('input[name="linkedTestCaseId"]').forEach((c) => {
        c.checked = all.checked;
      });
    });
  }

  document.querySelectorAll("tr.jtm-case-row").forEach((row) => {
    const assigneeSel = row.querySelector('form[data-form-kind="result"] select[name="assignedTo"]');
    const hidden = row.querySelector("input.jtm-step-assigned-hidden");
    if (!assigneeSel || !hidden) {
      return;
    }
    const sync = () => {
      hidden.value = assigneeSel.value || "";
    };
    sync();
    assigneeSel.addEventListener("change", sync);
  });
  };

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", initRunDetail, { once: true });
  } else {
    window.setTimeout(initRunDetail, 0);
  }
})();

(function () {
  "use strict";

  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (!form || !form.classList || !form.classList.contains("jtm-confirm-submit")) {
      return;
    }
    const message = form.getAttribute("data-confirm-message") || "Are you sure?";
    event.preventDefault();
    if (window.confirm(message)) {
      form.submit();
    }
  });
})();

/*
 * Failure analysis (triage) in the results table: state + cause note per
 * FAILED / BLOCKED result. Autosaves (select at once, note debounced and on
 * blur). Never touches the result status. Same-error groups: highlight them,
 * apply state + note of one failure to all. Analysis report as Markdown.
 */
(function () {
  "use strict";

  const NOTE_DELAY_MS = 700;
  /** testCaseId → views of that result (a case can be in the linked list and the results table). */
  const views = new Map();

  function post(url, params) {
    return fetch(url, {
      method: "POST",
      headers: crumb.wrap({
        "Content-Type": "application/x-www-form-urlencoded",
        "X-Requested-With": "XMLHttpRequest",
      }),
      body: params.toString(),
    }).then((rsp) => {
      if (!rsp.ok) {
        throw new Error("HTTP " + rsp.status);
      }
      return rsp.json();
    });
  }

  function showCounts(data) {
    document.querySelectorAll("[data-jtm-triaged]").forEach((el) => {
      el.textContent = String(data.triaged);
    });
  }

  /**
   * Links in an analysis note, as {url, label}; only http(s). Same rules as
   * NoteLinks.java (server-rendered chips) and the 3D facility.
   */
  function noteLinks(text) {
    const out = [];
    const seen = new Set();
    const re = /https?:\/\/[^\s<>"'`]+/gi;
    let m;
    while ((m = re.exec(text || "")) && out.length < 5) {
      const url = trimUrl(m[0]);
      let u;
      try {
        u = new URL(url);
      } catch (e) {
        continue;
      }
      if (!/^https?:$/.test(u.protocol) || !u.hostname || seen.has(url)) {
        continue;
      }
      seen.add(url);
      out.push({ url, label: linkLabel(u) });
    }
    return out;
  }

  function trimUrl(url) {
    const count = (s, c) => s.split(c).length - 1;
    let u = url;
    for (;;) {
      const before = u;
      u = u.replace(/[.,;:!?]+$/, "");
      if (u.endsWith(")") && count(u, "(") < count(u, ")")) u = u.slice(0, -1);
      if (u.endsWith("]") && count(u, "[") < count(u, "]")) u = u.slice(0, -1);
      if (u === before) return u;
    }
  }

  function linkLabel(u) {
    let path = u.pathname;
    try {
      path = decodeURI(path);
    } catch (e) {
      // keep encoded
    }
    const segments = path.split("/").filter(Boolean);
    const last = segments.length ? segments[segments.length - 1] : "";
    if (/^[A-Z][A-Z0-9_]+-\d+$/.test(last)) return last;
    const key = /(?:^|&)selectedIssue=([A-Z][A-Z0-9_]+-\d+)/.exec(u.search.replace(/^\?/, ""));
    if (key) return key[1];
    const issue = /\/(?:issues|pull|pulls|merge_requests)\/(\d+)(?:\/|$)/.exec(path);
    if (issue) return "#" + issue[1];
    const host = u.hostname.replace(/^www\./, "");
    const label = segments.length ? host + (segments.length === 1 ? "/" : "/…/") + last : host;
    return label.length > 40 ? label.slice(0, 39) + "…" : label;
  }

  function renderLinks(box, text) {
    if (!box) return;
    // no spread / replaceChildren: the page must also load in HtmlUnit (Jenkins tests)
    while (box.firstChild) {
      box.removeChild(box.firstChild);
    }
    noteLinks(text).forEach((l) => {
      const a = document.createElement("a");
      a.className = "jtm-triage__link";
      a.href = l.url;
      a.target = "_blank";
      a.rel = "noopener noreferrer";
      a.title = l.url;
      a.textContent = l.label;
      box.appendChild(a);
    });
  }

  function initForm(form) {
    const select = form.querySelector(".jtm-triage__state");
    const note = form.querySelector(".jtm-triage__note");
    const saved = form.querySelector(".jtm-triage__saved");
    const apply = form.querySelector(".jtm-triage__apply");
    const toggle = form.querySelector(".jtm-triage__same-toggle");
    const links = form.querySelector(".jtm-triage__links");
    const id = form.dataset.testCaseId;
    let timer = 0;
    let lastNote = note.value;
    let chain = Promise.resolve();

    const fit = () => {
      note.style.height = "auto";
      note.style.height = Math.min(note.scrollHeight + 2, 240) + "px";
    };
    fit();

    const refreshApply = () => {
      if (apply) {
        apply.disabled = select.value === "NOT_INVESTIGATED" && note.value.trim() === "";
        if (apply.disabled) {
          apply.title = "Set a state or write a note first";
        } else {
          apply.title = "Set state and note of this failure on all of them";
        }
      }
    };
    refreshApply();

    /** Shows a saved answer (of this form or of "apply to all"). */
    const show = (data, who) => {
      form.dataset.state = data.triageState;
      select.value = data.triageState;
      if (who !== form && data.triageNote !== undefined) {
        note.value = data.triageNote || "";
        lastNote = note.value;
        fit();
        renderLinks(links, note.value);
      }
      saved.textContent = "saved" + (data.triageBy ? " · " + data.triageBy : "");
      saved.classList.add("jtm-triage__saved--ok");
      window.setTimeout(() => saved.classList.remove("jtm-triage__saved--ok"), 1500);
      const cell = form.closest("td");
      if (cell) {
        cell.setAttribute("data-sort", data.triageState);
      }
      refreshApply();
    };
    if (!views.has(id)) {
      views.set(id, []);
    }
    views.get(id).push({ form, show });

    const showEverywhere = (data, who) => {
      (views.get(data.testCaseId) || []).forEach((v) => v.show(data, who));
    };

    const save = (params) => {
      // Serialise saves per row so an older answer never wins
      chain = chain.then(() => send(params)).catch(() => {});
      return chain;
    };

    const send = (params) => {
      params.set("testCaseId", id);
      form.classList.add("jtm-triage--saving");
      return post(form.dataset.triageUrl, params)
        .then((data) => {
          showEverywhere(data, form);
          showCounts(data);
        })
        .catch(() => {
          notificationBar.show("Analysis could not be saved. Please retry.", notificationBar.ERROR);
        })
        .finally(() => form.classList.remove("jtm-triage--saving"));
    };

    const flushNote = () => {
      window.clearTimeout(timer);
      if (note.value === lastNote) {
        return chain;
      }
      lastNote = note.value;
      return save(new URLSearchParams({ triageNote: note.value }));
    };

    select.addEventListener("change", () => {
      refreshApply();
      save(new URLSearchParams({ triageState: select.value }));
    });
    note.addEventListener("input", () => {
      fit();
      renderLinks(links, note.value);
      refreshApply();
      window.clearTimeout(timer);
      timer = window.setTimeout(flushNote, NOTE_DELAY_MS);
    });
    note.addEventListener("blur", flushNote);
    note.addEventListener("keydown", (e) => {
      if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
        e.preventDefault();
        note.blur();
      }
    });

    if (toggle) {
      toggle.addEventListener("click", () => highlight(form.dataset.errorGroup, toggle));
    }
    if (apply) {
      apply.addEventListener("click", () => {
        apply.disabled = true;
        // The note of this row first, then copy it
        flushNote()
          .then(() => post(apply.dataset.applyUrl, new URLSearchParams({ testCaseId: id })))
          .then((data) => {
            data.results.forEach((r) => showEverywhere(r, null));
            showCounts(data);
            notificationBar.show(data.results.length + " failures with the same error updated.", notificationBar.SUCCESS);
          })
          .catch(() => {
            notificationBar.show("Could not apply the analysis to the same errors. Please retry.", notificationBar.ERROR);
          })
          .finally(refreshApply);
      });
    }
  }

  /** Highlights all rows of one same-error group (click again: off). */
  function highlight(group, toggle) {
    const on = toggle.getAttribute("aria-pressed") !== "true";
    document.querySelectorAll(".jtm-same-error-hl").forEach((el) => el.classList.remove("jtm-same-error-hl"));
    document.querySelectorAll(".jtm-triage__same-toggle").forEach((t) => t.setAttribute("aria-pressed", "false"));
    if (!on || !group) {
      return;
    }
    document.querySelectorAll('[data-error-group="' + CSS.escape(group) + '"]').forEach((el) => {
      el.classList.add("jtm-same-error-hl");
      const t = el.querySelector && el.querySelector(".jtm-triage__same-toggle");
      if (t) {
        t.setAttribute("aria-pressed", "true");
      }
    });
  }

  function initReport() {
    document.querySelectorAll(".jtm-triage-report").forEach((btn) => {
      btn.addEventListener("click", () => {
        const url = btn.dataset.reportUrl;
        const load = () =>
          fetch(url, { headers: { Accept: "text/markdown" }, cache: "no-store" }).then((rsp) => {
            if (!rsp.ok) {
              throw new Error("HTTP " + rsp.status);
            }
            return rsp.text();
          });
        const failed = () => notificationBar.show("Could not load the analysis report. Please retry.", notificationBar.ERROR);
        if (!window.isSecureContext || !navigator.clipboard || !window.ClipboardItem) {
          // Plain HTTP: no clipboard API – show the text to copy instead
          load().then((text) => showReportDialog(text, url)).catch(failed);
          return;
        }
        // ClipboardItem with a promise keeps the click gesture (Safari)
        const blob = load().then((t) => new Blob([t], { type: "text/plain" }));
        navigator.clipboard
          .write([new ClipboardItem({ "text/plain": blob })])
          .then(() => notificationBar.show("Analysis report copied as Markdown – paste it into a ticket or chat.", notificationBar.SUCCESS))
          .catch(() => load().then((text) => showReportDialog(text, url)).catch(failed));
      });
    });
  }

  function showReportDialog(text, url) {
    let dlg = document.querySelector("dialog.jtm-report-dialog");
    if (!dlg) {
      dlg = document.createElement("dialog");
      dlg.className = "jtm-report-dialog";
      dlg.innerHTML =
        '<h2 class="jtm-report-dialog__title">Analysis report (Markdown)</h2>' +
        '<textarea class="jenkins-input jtm-report-dialog__text" readonly="readonly" rows="18" aria-label="Analysis report"></textarea>' +
        '<div class="jtm-report-dialog__actions">' +
        '<button type="button" class="jenkins-button jenkins-button--primary" data-act="copy">Copy</button>' +
        '<a class="jenkins-button" data-act="download">Download .md</a>' +
        '<button type="button" class="jenkins-button" data-act="close">Close</button>' +
        "</div>";
      document.body.appendChild(dlg);
      dlg.querySelector('[data-act="close"]').addEventListener("click", () => dlg.close());
      dlg.querySelector('[data-act="copy"]').addEventListener("click", () => {
        const ta = dlg.querySelector("textarea");
        ta.focus();
        ta.select();
        // Works without a secure context, inside the click
        const ok = document.execCommand("copy");
        notificationBar.show(ok ? "Analysis report copied as Markdown." : "Press Ctrl+C to copy the selected text.",
          ok ? notificationBar.SUCCESS : notificationBar.WARNING);
        if (ok) {
          dlg.close();
        }
      });
    }
    dlg.querySelector("textarea").value = text;
    dlg.querySelector('[data-act="download"]').setAttribute("href", url + "?download=1");
    dlg.showModal();
    const ta = dlg.querySelector("textarea");
    ta.select();
    ta.scrollTop = 0;
  }

  function init() {
    document.querySelectorAll("form.jtm-triage").forEach(initForm);
    initReport();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init, { once: true });
  } else {
    window.setTimeout(init, 0);
  }
})();
