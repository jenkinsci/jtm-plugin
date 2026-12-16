(function () {
  "use strict";

  const initNewRun = () => {
    const all = document.getElementById("jtm-newrun-linked-all");
    const filterSel = document.getElementById("jtm-newrun-type-filter");
    const projectSel = document.getElementById("projectScope");

    function rowVisible(row, mode, project) {
      if (project && (row.getAttribute("data-jtm-project") || "").trim() !== project) {
        return false;
      }
      const t = (row.getAttribute("data-jtm-type") || "").toUpperCase();
      if (mode === "manual") {
        return t === "MANUAL" || t === "EXPLORATORY";
      }
      if (mode === "automated") {
        return t === "AUTOMATED";
      }
      return true;
    }

    function applyTypeFilter() {
      const mode = filterSel && filterSel.value ? filterSel.value : "all";
      const project = projectSel && projectSel.value ? projectSel.value.trim() : "";
      const rows = document.querySelectorAll(".jtm-newrun-pick__row");
      rows.forEach((row) => {
        const show = rowVisible(row, mode, project);
        row.style.display = show ? "" : "none";
        if (!show) {
          const cb = row.querySelector('input[type="checkbox"]');
          if (cb) {
            cb.checked = false;
          }
        }
      });
      if (all) {
        all.checked = false;
      }
    }

    if (filterSel) {
      filterSel.addEventListener("change", applyTypeFilter);
    }
    if (projectSel) {
      projectSel.addEventListener("change", applyTypeFilter);
    }
    applyTypeFilter();

    if (all) {
      all.addEventListener("change", () => {
        const rows = document.querySelectorAll(".jtm-newrun-pick__row");
        rows.forEach((row) => {
          if (row.style.display === "none") {
            return;
          }
          const cb = row.querySelector('input[type="checkbox"]');
          if (cb) {
            cb.checked = all.checked;
          }
        });
      });
    }
  };

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", initNewRun, { once: true });
  } else {
    window.setTimeout(initNewRun, 0);
  }
})();
