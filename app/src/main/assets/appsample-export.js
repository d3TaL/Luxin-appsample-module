/**
 * AppSample Progress Export
 * ---------------------------
 * Pure JS module for browser / WebView / React.
 *
 * Usage on https://genshin-impact-map.appsample.com/ :
 *   1) Paste into DevTools Console, or
 *   2) Inject via WebView.evaluateJavaScript / injectJavaScript, or
 *   3) Load as userscript / bookmarklet.
 *
 * Output (default): progress_by_type
 *   { "o5": ["304","314",...], "o17": ["12","45"], ... }
 *
 * Compatible with appsample_to_kongying.py and progress_by_type.json.
 */

(function (root, factory) {
  if (typeof module === "object" && module.exports) {
    module.exports = factory();
  } else if (typeof define === "function" && define.amd) {
    define(factory);
  } else {
    root.AppSampleExport = factory();
  }
})(typeof self !== "undefined" ? self : this, function () {
  "use strict";

  const VERSION = "1.1.0";

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  function downloadJson(data, filename) {
    const blob = new Blob([JSON.stringify(data, null, 2)], {
      type: "application/json",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = filename || "progress_by_type.json";
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 2000);
  }

  function copyToClipboard(text) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      return navigator.clipboard.writeText(text).then(() => true).catch(() => false);
    }
    try {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.left = "-9999px";
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand("copy");
      document.body.removeChild(ta);
      return Promise.resolve(ok);
    } catch {
      return Promise.resolve(false);
    }
  }

  function normalizeTypeKey(key) {
    if (key == null) return null;
    const s = String(key).trim();
    if (/^o\d+$/i.test(s)) return s.toLowerCase();
    if (/^\d+$/.test(s)) return "o" + s;
    return s;
  }

  function toIdString(id) {
    return String(id).replace(/^o/i, "");
  }

  /** Merge many partial maps into one { type: Set<id> } */
  function mergeInto(target, partial) {
    if (!partial || typeof partial !== "object") return;
    for (const [rawKey, ids] of Object.entries(partial)) {
      const key = normalizeTypeKey(rawKey);
      if (!key) continue;
      if (!target[key]) target[key] = new Set();
      const list = Array.isArray(ids) ? ids : ids && typeof ids === "object" ? Object.keys(ids) : [];
      for (const id of list) {
        if (id == null || id === "") continue;
        target[key].add(toIdString(id));
      }
    }
  }

  function setsToArrays(mapOfSets) {
    const out = {};
    for (const [k, set] of Object.entries(mapOfSets)) {
      const arr = [...set].sort((a, b) => Number(a) - Number(b) || String(a).localeCompare(String(b)));
      if (arr.length) out[k] = arr;
    }
    return out;
  }

  function totalCount(byType) {
    return Object.values(byType).reduce((n, arr) => n + (arr?.length || 0), 0);
  }

  // ---------------------------------------------------------------------------
  // Source 1: React store (mapFound / foundIds / markersFound)
  // ---------------------------------------------------------------------------

  function findReactStores() {
    const stores = [];
    const roots = [
      document.getElementById("root"),
      document.getElementById("__next"),
      document.body,
    ].filter(Boolean);

    const visited = new WeakSet();

    function walkFiber(fiber, depth) {
      if (!fiber || depth > 40 || visited.has(fiber)) return;
      visited.add(fiber);

      const props = fiber.memoizedProps || fiber.pendingProps;
      const state = fiber.memoizedState;

      // Zustand / custom store on context value
      const value = props?.value;
      if (value?.store && typeof value.store.getState === "function") {
        try {
          stores.push(value.store.getState());
        } catch (_) {}
      }
      if (value && typeof value.getState === "function") {
        try {
          stores.push(value.getState());
        } catch (_) {}
      }

      // Direct state bags
      if (state && typeof state === "object") {
        if (state.mapFound || state.foundIds || state.markersFound || state.progress) {
          stores.push(state);
        }
        // linked list of hooks
        let s = state;
        let guard = 0;
        while (s && guard++ < 30) {
          if (s.memoizedState && typeof s.memoizedState === "object") {
            const m = s.memoizedState;
            if (m.mapFound || m.foundIds || m.markersFound) stores.push(m);
          }
          s = s.next;
        }
      }

      if (props && typeof props === "object") {
        if (props.mapFound || props.foundIds) stores.push(props);
      }

      walkFiber(fiber.child, depth + 1);
      walkFiber(fiber.sibling, depth + 1);
    }

    for (const root of roots) {
      const key = Object.keys(root).find(
        (k) => k.startsWith("__reactContainer$") || k.startsWith("__reactFiber$")
      );
      if (!key) continue;
      let fiber = root[key];
      if (fiber?.stateNode?.current) fiber = fiber.stateNode.current;
      walkFiber(fiber, 0);
    }

    // Also try filter buttons (More Markable Markers technique)
    document.querySelectorAll("button[title] img[src*='markers'], button[title] img[src*='marker']").forEach((img) => {
      const btn = img.closest("button");
      if (!btn) return;
      const fiberKey = Object.keys(btn).find((k) => k.startsWith("__reactFiber$"));
      if (!fiberKey) return;
      let fiber = btn[fiberKey];
      let guard = 0;
      while (fiber && guard++ < 25) {
        const store = fiber.memoizedProps?.value?.store;
        if (store && typeof store.getState === "function") {
          try {
            stores.push(store.getState());
          } catch (_) {}
          break;
        }
        fiber = fiber.return;
      }
    });

    return stores;
  }

  function extractFromStoreState(state) {
    const partial = {};
    if (!state || typeof state !== "object") return partial;

    // mapFound: { o5: number }  — only counts, not IDs (weak)
    // foundIds / markersFound / collected: { o5: ["1","2"] } or { o5: { "1": true } }
    const candidates = [
      state.foundIds,
      state.markersFound,
      state.collected,
      state.progress,
      state.mapProgress,
      state.found,
      state.userProgress,
    ];

    for (const c of candidates) {
      if (!c || typeof c !== "object") continue;
      for (const [k, v] of Object.entries(c)) {
        const key = normalizeTypeKey(k);
        if (!key) continue;
        if (Array.isArray(v)) {
          partial[key] = v.map(toIdString);
        } else if (v && typeof v === "object") {
          // set-like or id->bool
          partial[key] = Object.entries(v)
            .filter(([, val]) => val === true || val === 1 || typeof val === "string")
            .map(([id, val]) => (typeof val === "string" && /^\d+$/.test(val) ? val : toIdString(id)));
        }
      }
    }

    // Some builds keep a flat list: [{ type, id }, ...]
    if (Array.isArray(state.foundList)) {
      for (const item of state.foundList) {
        const key = normalizeTypeKey(item.type || item.label || item.category);
        const id = item.id ?? item.markerId ?? item.mid;
        if (key && id != null) {
          if (!partial[key]) partial[key] = [];
          partial[key].push(toIdString(id));
        }
      }
    }

    return partial;
  }

  // ---------------------------------------------------------------------------
  // Source 2: localStorage / sessionStorage
  // ---------------------------------------------------------------------------

  function extractFromWebStorage() {
    const partial = {};
    const storages = [];
    try {
      storages.push(localStorage);
    } catch (_) {}
    try {
      storages.push(sessionStorage);
    } catch (_) {}

    const interesting = /progress|found|collect|marker|mapFound|gim_/i;

    for (const storage of storages) {
      for (let i = 0; i < storage.length; i++) {
        const key = storage.key(i);
        if (!key || !interesting.test(key)) continue;
        let raw;
        try {
          raw = storage.getItem(key);
        } catch {
          continue;
        }
        if (!raw || raw.length < 2) continue;
        try {
          const data = JSON.parse(raw);
          if (data && typeof data === "object") {
            // direct by_type shape
            if (Object.keys(data).some((k) => /^o\d+$/i.test(k))) {
              mergeInto(
                Object.fromEntries(
                  Object.entries(data).map(([k, v]) => [k, new Set(Array.isArray(v) ? v.map(String) : [])])
                ),
                null
              );
              for (const [k, v] of Object.entries(data)) {
                const nk = normalizeTypeKey(k);
                if (nk && Array.isArray(v)) partial[nk] = v.map(toIdString);
              }
            }
            // nested
            const nested = data.by_type || data.foundIds || data.progress || data.mapFound;
            if (nested && typeof nested === "object") {
              for (const [k, v] of Object.entries(nested)) {
                const nk = normalizeTypeKey(k);
                if (!nk) continue;
                if (Array.isArray(v)) partial[nk] = v.map(toIdString);
                else if (typeof v === "object") partial[nk] = Object.keys(v).map(toIdString);
              }
            }
          }
        } catch (_) {}
      }
    }
    return partial;
  }

  // ---------------------------------------------------------------------------
  // Source 3: window for public cloud progress (Free Cloud Save)
  // ---------------------------------------------------------------------------

  async function tryFetchCloudProgress() {
    const urls = [
      "https://game-data.lemonapi.com/gim/collect_progress.v1.json",
      "https://game-data.lemonapi.com/gim/collect_progress.json",
    ];
    for (const url of urls) {
      try {
        const res = await fetch(url, { credentials: "include", cache: "no-store" });
        if (!res.ok) continue;
        const data = await res.json();
        // Expect various shapes
        if (data && typeof data === "object") {
          if (data.by_type || data.foundIds || data.progress) {
            return data.by_type || data.foundIds || data.progress;
          }
          if (Object.keys(data).some((k) => /^o\d+$/i.test(k))) return data;
        }
      } catch (_) {}
    }
    return null;
  }

  // ---------------------------------------------------------------------------
  // Source 4: window._markAsFound presence + DOM scan (last resort counts only)
  // ---------------------------------------------------------------------------

  function extractFromDomHints() {
    const partial = {};
    // Buttons often title="Name: o123" after userscripts
    document.querySelectorAll("button[title]").forEach((btn) => {
      const title = btn.getAttribute("title") || "";
      const m = title.match(/\bo(\d+)\b/i);
      // found/total text nearby is unreliable for IDs
      void m;
    });
    return partial;
  }

  // ---------------------------------------------------------------------------
  // Public API
  // ---------------------------------------------------------------------------

  /**
   * Collect progress from all available sources on the current page.
   * @returns {Promise<{ byType: Record<string,string[]>, sources: string[], total: number, meta: object }>}
   */
  async function collectProgress() {
    const acc = {}; // type -> Set
    const sources = [];

    // React stores
    const stores = findReactStores();
    let storeHit = false;
    for (const st of stores) {
      const part = extractFromStoreState(st);
      if (Object.keys(part).length) {
        mergeInto(acc, part);
        storeHit = true;
      }
    }
    if (storeHit) sources.push("react-store");

    // Web storage
    const fromLs = extractFromWebStorage();
    if (Object.keys(fromLs).length) {
      mergeInto(acc, fromLs);
      sources.push("web-storage");
    }

    // Cloud (may work when Free Cloud Save + public URL)
    const cloud = await tryFetchCloudProgress();
    if (cloud && typeof cloud === "object") {
      mergeInto(acc, cloud);
      sources.push("cloud-progress");
    }

    // DOM (usually empty for IDs)
    const dom = extractFromDomHints();
    if (Object.keys(dom).length) {
      mergeInto(acc, dom);
      sources.push("dom");
    }

    const byType = setsToArrays(acc);
    return {
      byType,
      sources,
      total: totalCount(byType),
      meta: {
        version: VERSION,
        url: typeof location !== "undefined" ? location.href : "",
        exportedAt: new Date().toISOString(),
        host: typeof location !== "undefined" ? location.host : "",
      },
    };
  }

  /**
   * Export and optionally download / copy / postMessage.
   * @param {object} options
   * @param {'by_type'|'compact'|'full'} [options.format='by_type']
   * @param {boolean} [options.download=true]
   * @param {boolean} [options.copy=true]
   * @param {boolean} [options.postMessage=true]  // for WebView / parent React
   * @param {string}  [options.messageType='APPSAMPLE_PROGRESS']
   * @param {string}  [options.filename]
   */
  async function exportProgress(options = {}) {
    const {
      format = "by_type",
      download = true,
      copy = true,
      postMessage: doPost = true,
      messageType = "APPSAMPLE_PROGRESS",
      filename,
    } = options;

    const result = await collectProgress();
    const { byType, sources, total, meta } = result;

    let payload;
    if (format === "by_type") {
      payload = byType;
    } else if (format === "compact") {
      payload = {
        exported_at: meta.exportedAt.slice(0, 10),
        total,
        sources,
        by_type: Object.fromEntries(
          Object.entries(byType).map(([type, ids]) => [
            type,
            {
              label_id: Number(String(type).replace(/^o/i, "")) || null,
              count: ids.length,
              ids: ids.map((x) => (Number(x) == x ? Number(x) : x)),
            },
          ])
        ),
      };
    } else {
      payload = { meta, sources, total, by_type: byType };
    }

    const text = JSON.stringify(payload, null, 2);

    if (copy) await copyToClipboard(text);
    if (download && total > 0) {
      const name =
        filename ||
        (format === "by_type"
          ? "progress_by_type.json"
          : format === "compact"
            ? "progress_compact.json"
            : "appsample_progress_full.json");
      downloadJson(payload, name);
    }

    if (doPost && typeof window !== "undefined") {
      try {
        window.postMessage({ type: messageType, payload, sources, total, meta }, "*");
      } catch (_) {}
      // React Native WebView
      try {
        if (window.ReactNativeWebView && typeof window.ReactNativeWebView.postMessage === "function") {
          window.ReactNativeWebView.postMessage(
            JSON.stringify({ type: messageType, payload, sources, total, meta })
          );
        }
      } catch (_) {}
    }

    return { payload, sources, total, meta };
  }

  /**
   * Minimal one-liner for console / inject:
   *   AppSampleExport.quick()
   */
  async function quick() {
    const r = await exportProgress({ format: "by_type", download: true, copy: true, postMessage: true });
    console.log(
      `[AppSampleExport] total=${r.total} types=${Object.keys(r.payload).length} sources=${r.sources.join(",") || "none"}`
    );
    if (r.total === 0) {
      console.warn(
        "[AppSampleExport] No found IDs. Open the map signed-in, wait until markers load, then run again. " +
          "If you use only local (no cloud) progress, ensure the React store has loaded (filter panel open)."
      );
    }
    return r;
  }

  return {
    VERSION,
    collectProgress,
    exportProgress,
    quick,
    // for custom pipelines
    normalizeTypeKey,
    downloadJson,
  };
});
