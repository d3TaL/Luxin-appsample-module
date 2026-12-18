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

  const VERSION = "1.2.0";

  const SENSITIVE_KEY_RE =
    /auth|token|secret|pass|email|uid|apikey|api_key|credential|cookie|session|refresh|jwt|phone|photo|id_token|sts|firebase/i;
  const INTERESTING_STORAGE_RE =
    /progress|found|collect|marker|mapFound|gim_|appsample|save|state|store|check|mark|pin|user|sync|persist/i;
  const INTERESTING_STORE_KEY_RE =
    /found|collect|progress|mark|pin|map|save|sync|filter|check|item|data|store|state|label|layer|node|^o\d+$/i;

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

  function isIdPrimitive(val) {
    return (
      (typeof val === "string" && val.length > 0 && val.length <= 32) ||
      (typeof val === "number" && Number.isFinite(val))
    );
  }

  function extractIdList(v) {
    if (v == null) return [];
    if (v instanceof Set) {
      const out = [];
      for (const item of v) {
        if (isIdPrimitive(item)) out.push(toIdString(item));
        else if (item && typeof item === "object") {
          const id = item.id ?? item.markerId ?? item.mid;
          if (isIdPrimitive(id)) out.push(toIdString(id));
        }
      }
      return out;
    }
    if (v instanceof Map) {
      const out = [];
      for (const [k, val] of v.entries()) {
        if (val === true || val === 1 || typeof val === "string") {
          if (isIdPrimitive(k)) out.push(toIdString(k));
        }
      }
      return out;
    }
    if (Array.isArray(v)) {
      const out = [];
      for (const item of v) {
        if (isIdPrimitive(item)) out.push(toIdString(item));
        else if (item && typeof item === "object") {
          const id = item.id ?? item.markerId ?? item.mid;
          if (isIdPrimitive(id)) out.push(toIdString(id));
        }
      }
      return out;
    }
    if (typeof v === "object") {
      return Object.entries(v)
        .filter(([, val]) => val === true || (typeof val === "string" && /^\d+$/.test(val)))
        .map(([id, val]) => (typeof val === "string" && /^\d+$/.test(val) ? val : toIdString(id)));
    }
    return [];
  }

  /** Merge many partial maps into one { type: Set<id> }. Returns count of added IDs. */
  function mergeInto(target, partial) {
    if (!partial || typeof partial !== "object") return 0;
    let added = 0;
    for (const [rawKey, ids] of Object.entries(partial)) {
      const key = normalizeTypeKey(rawKey);
      if (!key) continue;
      const list = extractIdList(ids);
      if (!list.length) continue;
      if (!target[key]) target[key] = new Set();
      for (const id of list) {
        if (id == null || id === "") continue;
        const s = toIdString(id);
        if (!target[key].has(s)) {
          target[key].add(s);
          added++;
        }
      }
    }
    return added;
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
    const seenStores = new Set();
    const roots = [
      document.getElementById("root"),
      document.getElementById("__next"),
      document.body,
    ].filter(Boolean);

    function pushStore(obj) {
      if (!obj || typeof obj !== "object" || seenStores.has(obj)) return;
      seenStores.add(obj);
      stores.push(obj);
    }

    const visited = new WeakSet();
    let walked = 0;
    const MAX_NODES = 12000;

    function walkFiber(fiber, depth) {
      if (!fiber || depth > 120 || walked >= MAX_NODES || visited.has(fiber)) return;
      visited.add(fiber);
      walked++;

      const props = fiber.memoizedProps || fiber.pendingProps;
      const state = fiber.memoizedState;

      // Zustand / Redux / custom store on context value
      const value = props?.value;
      if (value?.store && typeof value.store.getState === "function") {
        try {
          pushStore(value.store.getState());
        } catch (_) {}
      }
      if (value && typeof value.getState === "function") {
        try {
          pushStore(value.getState());
        } catch (_) {}
      }

      // Direct state bags / hooks
      if (state && typeof state === "object") {
        if (
          state.mapFound ||
          state.foundIds ||
          state.markersFound ||
          state.progress ||
          state.foundMarkers ||
          state.collected
        ) {
          pushStore(state);
        }
        let s = state;
        let guard = 0;
        while (s && guard++ < 40) {
          const m = s.memoizedState;
          if (m && typeof m === "object") {
            if (
              m.mapFound ||
              m.foundIds ||
              m.markersFound ||
              m.foundMarkers ||
              m.collected ||
              m.mapProgress ||
              m.userProgress
            ) {
              pushStore(m);
            }
          }
          s = s.next;
        }
      }

      if (props && typeof props === "object") {
        if (props.mapFound || props.foundIds || props.markersFound || props.foundMarkers) {
          pushStore(props);
        }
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
      while (fiber && guard++ < 35) {
        const store = fiber.memoizedProps?.value?.store;
        if (store && typeof store.getState === "function") {
          try {
            pushStore(store.getState());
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

    // foundIds / markersFound / collected / progress / etc.
    const candidates = [
      state.foundIds,
      state.markersFound,
      state.foundMarkers,
      state.collected,
      state.progress,
      state.mapProgress,
      state.found,
      state.userProgress,
      state.marked,
      state.markedIds,
    ];

    for (const c of candidates) {
      if (!c || typeof c !== "object") continue;
      const entries = c instanceof Map ? [...c.entries()] : Object.entries(c);
      for (const [k, v] of entries) {
        const key = normalizeTypeKey(k);
        if (!key) continue;
        const ids = extractIdList(v);
        if (ids.length) {
          partial[key] = (partial[key] || []).concat(ids);
        }
      }
    }

    // Flat lists: [{ type, id }, ...]
    const flatLists = [state.foundList, state.markedList, state.collectedList];
    for (const list of flatLists) {
      if (!Array.isArray(list)) continue;
      for (const item of list) {
        if (!item || typeof item !== "object") continue;
        const key = normalizeTypeKey(item.type || item.label || item.label_id || item.category);
        const id = item.id ?? item.markerId ?? item.mid;
        if (key && isIdPrimitive(id)) {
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

    for (const storage of storages) {
      for (let i = 0; i < storage.length; i++) {
        const key = storage.key(i);
        if (!key || SENSITIVE_KEY_RE.test(key) || !INTERESTING_STORAGE_RE.test(key)) continue;
        let raw;
        try {
          raw = storage.getItem(key);
        } catch {
          continue;
        }
        if (!raw || raw.length < 2) continue;
        try {
          const data = JSON.parse(raw);
          if (!data || typeof data !== "object") continue;
          // direct by_type shape
          if (Object.keys(data).some((k) => /^o\d+$/i.test(k))) {
            for (const [k, v] of Object.entries(data)) {
              const nk = normalizeTypeKey(k);
              const ids = extractIdList(v);
              if (nk && ids.length) partial[nk] = (partial[nk] || []).concat(ids);
            }
          }
          // nested
          const nested = data.by_type || data.foundIds || data.markersFound || data.progress || data.collected;
          if (nested && typeof nested === "object") {
            for (const [k, v] of Object.entries(nested)) {
              const nk = normalizeTypeKey(k);
              const ids = extractIdList(v);
              if (nk && ids.length) partial[nk] = (partial[nk] || []).concat(ids);
            }
          }
        } catch (_) {}
      }
    }
    return partial;
  }

  // ---------------------------------------------------------------------------
  // Source 3: public cloud progress (Free Cloud Save)
  // ---------------------------------------------------------------------------

  async function tryFetchCloudProgress() {
    const urls = [
      "https://game-data.lemonapi.com/gim/collect_progress.v1.json",
      "https://game-data.lemonapi.com/gim/collect_progress.json",
    ];
    for (const url of urls) {
      try {
        // Server returns Access-Control-Allow-Origin: *, so credentials must be "omit"
        const res = await fetch(url, { credentials: "omit", cache: "no-store" });
        if (!res.ok) continue;
        const data = await res.json();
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
  // Diagnostics (schema / key names / shapes only — NO secrets or tokens)
  // ---------------------------------------------------------------------------

  function describeValueShape(v) {
    if (v === null) return "null";
    if (v === undefined) return "undefined";
    if (v instanceof Set) return `Set(${v.size})`;
    if (v instanceof Map) {
      const sampleKeys = [...v.keys()].slice(0, 6).map((k) => (SENSITIVE_KEY_RE.test(String(k)) ? "[redacted]" : String(k)));
      return `Map(${v.size})[${sampleKeys.join(",")}]`;
    }
    if (Array.isArray(v)) {
      const firstType = v.length ? typeof v[0] : "";
      return `Array(${v.length}${firstType ? ":" + firstType : ""})`;
    }
    if (typeof v === "object") {
      const keys = Object.keys(v);
      const sampleKeys = keys.slice(0, 10).map((k) => {
        if (SENSITIVE_KEY_RE.test(k)) return `${k}:[redacted]`;
        const iv = v[k];
        if (iv instanceof Set) return `${k}:Set(${iv.size})`;
        if (iv instanceof Map) return `${k}:Map(${iv.size})`;
        if (Array.isArray(iv)) return `${k}:Arr(${iv.length})`;
        if (iv && typeof iv === "object") return `${k}:Obj(${Object.keys(iv).length})`;
        return `${k}:${typeof iv}`;
      });
      return `Obj(${keys.length}){${sampleKeys.join(", ")}}`;
    }
    return typeof v;
  }

  function inspectStorage(storage) {
    const out = [];
    if (!storage) return out;
    try {
      for (let i = 0; i < storage.length; i++) {
        const key = storage.key(i);
        if (!key) continue;
        if (SENSITIVE_KEY_RE.test(key)) {
          out.push({ key, redacted: true });
          continue;
        }
        let raw = "";
        try {
          raw = storage.getItem(key) || "";
        } catch (_) {}
        const item = { key, len: raw.length };
        if (raw.length >= 2 && (raw[0] === "{" || raw[0] === "[")) {
          try {
            const parsed = JSON.parse(raw);
            if (Array.isArray(parsed)) {
              item.shape = `Array(${parsed.length})`;
            } else if (parsed && typeof parsed === "object") {
              item.shape = `Obj(${Object.keys(parsed).length})`;
              item.topKeys = Object.keys(parsed).slice(0, 12).map((k) => (SENSITIVE_KEY_RE.test(k) ? "[redacted]" : k));
            }
          } catch (_) {
            item.shape = "invalid_json";
          }
        } else {
          item.shape = "string";
        }
        out.push(item);
      }
    } catch (e) {
      out.push({ error: String(e) });
    }
    return out.slice(0, 80);
  }

  async function inspectIndexedDB() {
    const report = { supported: false, dbs: [] };
    if (typeof indexedDB === "undefined" || typeof indexedDB.databases !== "function") {
      return report;
    }
    report.supported = true;
    try {
      const list = await indexedDB.databases();
      for (const info of list.slice(0, 20)) {
        const name = info.name || "";
        const dbEntry = { name, version: info.version };
        if (!name || SENSITIVE_KEY_RE.test(name)) {
          dbEntry.skipped = "sensitive_name";
          report.dbs.push(dbEntry);
          continue;
        }
        try {
          const db = await new Promise((resolve, reject) => {
            const req = indexedDB.open(name);
            req.onsuccess = () => resolve(req.result);
            req.onerror = () => reject(req.error);
          });
          dbEntry.stores = [];
          for (const storeName of [...db.objectStoreNames].slice(0, 15)) {
            const storeInfo = { name: storeName };
            if (SENSITIVE_KEY_RE.test(storeName)) {
              storeInfo.skipped = "sensitive_name";
              dbEntry.stores.push(storeInfo);
              continue;
            }
            try {
              const tx = db.transaction(storeName, "readonly");
              const st = tx.objectStore(storeName);
              storeInfo.count = await new Promise((resolve) => {
                const c = st.count();
                c.onsuccess = () => resolve(c.result);
                c.onerror = () => resolve(-1);
              });
              const firstKey = await new Promise((resolve) => {
                const c = st.openCursor();
                c.onsuccess = () => {
                  const cur = c.result;
                  if (!cur) return resolve(null);
                  const val = cur.value;
                  resolve({
                    keyType: typeof cur.key,
                    valShape: val && typeof val === "object" ? describeValueShape(val) : typeof val,
                  });
                };
                c.onerror = () => resolve(null);
              });
              if (firstKey) storeInfo.sample = firstKey;
            } catch (se) {
              storeInfo.error = String(se);
            }
            dbEntry.stores.push(storeInfo);
          }
          db.close();
        } catch (de) {
          dbEntry.error = String(de);
        }
        report.dbs.push(dbEntry);
      }
    } catch (e) {
      report.error = String(e);
    }
    return report;
  }

  async function inspectLemonApi() {
    const urls = [
      "https://game-data.lemonapi.com/gim/collect_progress.v1.json",
      "https://game-data.lemonapi.com/gim/collect_progress.json",
    ];
    const results = [];
    for (const url of urls) {
      try {
        const res = await fetch(url, { credentials: "omit", cache: "no-store" });
        const item = { url, status: res.status, ok: res.ok };
        if (res.ok) {
          const data = await res.json();
          if (data && typeof data === "object") {
            item.topKeys = Object.keys(data).slice(0, 12);
          }
        }
        results.push(item);
      } catch (e) {
        results.push({ url, error: String(e) });
      }
    }
    return results;
  }

  async function diagnose() {
    const roots = [
      ["#root", document.getElementById("root")],
      ["#__next", document.getElementById("__next")],
      ["body", document.body],
    ];
    const reactRoots = roots
      .filter(([, el]) => el && Object.keys(el).some((k) => k.startsWith("__react")))
      .map(([name]) => name);

    const stores = findReactStores();
    const storeSummaries = [];
    const seenSig = new Set();
    for (const st of stores) {
      if (!st || typeof st !== "object") continue;
      const allKeys = Object.keys(st);
      const sig = allKeys.slice(0, 40).join("|");
      if (seenSig.has(sig)) continue;
      seenSig.add(sig);
      const summary = {
        keyCount: allKeys.length,
        keys: allKeys.slice(0, 35).map((k) => (SENSITIVE_KEY_RE.test(k) ? `${k}:[redacted]` : k)),
        interesting: {},
      };
      for (const k of allKeys) {
        if (SENSITIVE_KEY_RE.test(k)) continue;
        if (INTERESTING_STORE_KEY_RE.test(k)) {
          summary.interesting[k] = describeValueShape(st[k]);
        }
      }
      if (st.mapFound && typeof st.mapFound === "object" && !SENSITIVE_KEY_RE.test("mapFound")) {
        const mfKeys = Object.keys(st.mapFound);
        summary.mapFoundSample = {
          count: mfKeys.length,
          entries: mfKeys.slice(0, 8).map((k) => [k, describeValueShape(st.mapFound[k])]),
        };
      }
      storeSummaries.push(summary);
      if (storeSummaries.length >= 12) break;
    }

    const interestingGlobals = [];
    try {
      for (const k of Object.getOwnPropertyNames(window)) {
        if (SENSITIVE_KEY_RE.test(k)) continue;
        if (/map|marker|found|progress|store|redux|zustand|gim|appsample|markAsFound/i.test(k)) {
          interestingGlobals.push(`${k}:${typeof window[k]}`);
        }
      }
    } catch (_) {}

    const filterBtns = document.querySelectorAll("button[title] img[src*='marker']").length;
    const allTitledBtns = document.querySelectorAll("button[title]").length;
    const idb = await inspectIndexedDB();
    const lemon = await inspectLemonApi();

    return {
      version: VERSION,
      url: location.href.split("?")[0],
      title: document.title,
      ready: document.readyState,
      react: {
        roots: reactRoots,
        storesFound: stores.length,
        storeSummaries,
        filterMarkerBtns: filterBtns,
        allTitledBtns,
      },
      globals: interestingGlobals.slice(0, 40),
      localStorage: inspectStorage(typeof localStorage !== "undefined" ? localStorage : null),
      sessionStorage: inspectStorage(typeof sessionStorage !== "undefined" ? sessionStorage : null),
      indexedDB: idb,
      lemonapi: lemon,
    };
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
    let storeAdded = 0;
    for (const st of stores) {
      const part = extractFromStoreState(st);
      if (Object.keys(part).length) {
        storeAdded += mergeInto(acc, part);
      }
    }
    if (storeAdded > 0) sources.push("react-store");

    // Web storage
    const fromLs = extractFromWebStorage();
    if (Object.keys(fromLs).length && mergeInto(acc, fromLs) > 0) {
      sources.push("web-storage");
    }

    // Cloud (may work when Free Cloud Save + public URL)
    const cloud = await tryFetchCloudProgress();
    if (cloud && typeof cloud === "object" && mergeInto(acc, cloud) > 0) {
      sources.push("cloud-progress");
    }

    // DOM (usually empty for IDs)
    const dom = extractFromDomHints();
    if (Object.keys(dom).length && mergeInto(acc, dom) > 0) {
      sources.push("dom");
    }

    const byType = setsToArrays(acc);
    return {
      byType,
      sources,
      total: totalCount(byType),
      meta: {
        version: VERSION,
        url: typeof location !== "undefined" ? location.href.split("?")[0] : "",
        exportedAt: new Date().toISOString(),
        host: typeof location !== "undefined" ? location.host : "",
        storesScanned: stores.length,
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
    diagnose,
    quick,
    // for custom pipelines
    normalizeTypeKey,
    downloadJson,
  };
});
