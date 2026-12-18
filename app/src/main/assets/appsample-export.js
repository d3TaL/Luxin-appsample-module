/**
 * AppSample Progress Export
 * ---------------------------
 * Pure JS module for browser / WebView / React on https://genshin-impact-map.appsample.com/.
 *
 * Reads the logged-in user's personal `found` Set from the AppSample React AppProvider
 * (`app.store.getState().found`) and enriches each marker ID with metadata from
 * `app.catalog.all` (`mapId`, `type`, `position: { x: lng, y: lat }`) and
 * `app.data.messages.markers` (`label_name`).
 *
 * NOTE: Do NOT fetch game-data.lemonapi.com/gim/collect_progress.v1.json —
 * that file is the global catalog of all collectible pins in the game, NOT user progress.
 *
 * Output (default): `collected` (compatible with Luxin `AppsampleProgressImporter`)
 *   [
 *     { "id": 304, "map_id": 2, "label_id": 5, "label_name": "Anemoculus", "lng": 0.46104, "lat": 0.25128 },
 *     { "id": 3898, "map_id": 0, "label_id": 0 }
 *   ]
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

  const VERSION = "2.0.0";

  const SENSITIVE_KEY_RE =
    /auth|token|secret|pass|email|uid|apikey|api_key|credential|cookie|session|refresh|jwt|phone|photo|id_token|sts|firebase/i;
  const INTERESTING_STORE_KEY_RE =
    /found|collect|progress|mark|pin|map|save|sync|filter|check|item|data|store|state|label|layer|node|^o\d+$/i;

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  function round5(n) {
    const r = Math.round(n * 100000) / 100000;
    return r === 0 ? 0 : r;
  }

  function downloadJson(data, filename) {
    const blob = new Blob([JSON.stringify(data, null, 2)], {
      type: "application/json",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = filename || defaultCollectedFilename();
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 2000);
  }

  function defaultCollectedFilename() {
    const day = new Date().toISOString().slice(0, 10);
    return `appsample-collected-${day}.json`;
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

  function parseLabelId(typeStr) {
    if (!typeStr) return 0;
    const m = String(typeStr).trim().match(/^o?(\d+)$/i);
    return m ? Number(m[1]) : 0;
  }

  function cleanLabelName(raw) {
    if (raw == null) return "";
    return String(raw).replace(/\u00a0/g, " ").trim();
  }

  function extractFoundIds(foundVal) {
    const out = [];
    if (!foundVal) return out;
    if (foundVal instanceof Set) {
      for (const item of foundVal) out.push(item);
      return out;
    }
    if (foundVal instanceof Map) {
      for (const [k, v] of foundVal.entries()) {
        if (v) out.push(k);
      }
      return out;
    }
    if (Array.isArray(foundVal)) {
      return foundVal.slice();
    }
    if (typeof foundVal === "object") {
      for (const [k, v] of Object.entries(foundVal)) {
        if (v === true || v === 1) out.push(k);
      }
    }
    return out;
  }

  // ---------------------------------------------------------------------------
  // React Fiber discovery (AppSample Next.js AppProvider)
  // ---------------------------------------------------------------------------

  function isAppController(obj) {
    return (
      obj &&
      typeof obj === "object" &&
      obj.store &&
      typeof obj.store.getState === "function" &&
      obj.catalog &&
      typeof obj.catalog === "object"
    );
  }

  function findAppControllerAndStores() {
    let app = null;
    const stores = [];
    const seenStores = new Set();

    function pushStore(obj) {
      if (!obj || typeof obj !== "object" || seenStores.has(obj)) return;
      seenStores.add(obj);
      stores.push(obj);
    }

    const roots = [
      document.getElementById("__next"),
      document.getElementById("root"),
      document.body,
      document.documentElement,
    ].filter(Boolean);
    if (document.body && document.body.children) {
      const kids = document.body.children;
      for (let i = 0; i < kids.length && i < 12; i++) roots.push(kids[i]);
    }

    const visited = new WeakSet();
    let walked = 0;
    const MAX_NODES = 12000;

    function inspectFiber(fiber) {
      const props = fiber.memoizedProps || fiber.pendingProps;
      const value = props?.value;
      if (value && typeof value === "object") {
        if (!app && isAppController(value)) {
          app = value;
        }
        if (value.store && typeof value.store.getState === "function") {
          try {
            pushStore(value.store.getState());
          } catch (_) {}
        }
        if (typeof value.getState === "function") {
          try {
            pushStore(value.getState());
          } catch (_) {}
        }
      }
      const state = fiber.memoizedState;
      if (state && typeof state === "object" && (state.found instanceof Set || state.mapFound)) {
        pushStore(state);
      }
    }

    function walkFiber(fiber, depth) {
      if (!fiber || depth > 120 || walked >= MAX_NODES || visited.has(fiber)) return;
      visited.add(fiber);
      walked++;
      inspectFiber(fiber);
      if (app) return;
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
      if (app) break;
    }

    // Fallback: walk up from any filter button
    if (!app) {
      document.querySelectorAll("button[title] img[src*='marker']").forEach((img) => {
        if (app) return;
        const btn = img.closest("button");
        if (!btn) return;
        const fiberKey = Object.keys(btn).find((k) => k.startsWith("__reactFiber$"));
        if (!fiberKey) return;
        let fiber = btn[fiberKey];
        let guard = 0;
        while (fiber && guard++ < 40) {
          inspectFiber(fiber);
          if (app) break;
          fiber = fiber.return;
        }
      });
    }

    if (app) {
      try {
        pushStore(app.store.getState());
      } catch (_) {}
    }

    return { app, stores };
  }

  function getCatalogMarkers(app) {
    if (!app || !app.catalog) return [];
    const c = app.catalog;
    if (Array.isArray(c.all) && c.all.length) return c.all;
    if (Array.isArray(c.allMarkers) && c.allMarkers.length) return c.allMarkers;
    if (Array.isArray(c.officialMarkers) && c.officialMarkers.length) return c.officialMarkers;
    if (Array.isArray(c.current) && c.current.length) return c.current;
    return [];
  }

  function buildMarkerIndex(app, storeState) {
    const index = new Map();
    const list = getCatalogMarkers(app);
    for (const m of list) {
      if (m && m.id != null) {
        const key = String(m.id);
        if (!index.has(key)) index.set(key, m);
      }
    }
    if (index.size === 0 && storeState && Array.isArray(storeState.markers)) {
      for (const m of storeState.markers) {
        if (m && m.id != null) {
          const key = String(m.id);
          if (!index.has(key)) index.set(key, m);
        }
      }
    }
    return index;
  }

  function getLabelNames(app) {
    const m = app?.data?.messages?.markers;
    return m && typeof m === "object" ? m : {};
  }

  // ---------------------------------------------------------------------------
  // Collector
  // ---------------------------------------------------------------------------

  function buildCollectedFromState(app, state) {
    const markerIndex = buildMarkerIndex(app, state);
    const labelNames = getLabelNames(app);
    const rawFound = extractFoundIds(state?.found);

    const byId = new Map();
    const byTypeSets = {};
    let withCoords = 0;
    let withoutCoords = 0;
    let skippedNonNumeric = 0;

    for (const rawId of rawFound) {
      const idStr = String(rawId).trim();
      if (!/^\d+$/.test(idStr)) {
        skippedNonNumeric++;
        continue;
      }
      const idNum = Number(idStr);
      if (!Number.isSafeInteger(idNum) || byId.has(idNum)) continue;

      const m = markerIndex.get(idStr);
      if (m) {
        const typeStr = typeof m.type === "string" ? m.type.trim() : "";
        const labelId = parseLabelId(typeStr);
        const rawMapId = m.mapId ?? m.map_id ?? m.mid ?? 0;
        const mapId = Number.isFinite(Number(rawMapId)) ? Number(rawMapId) : 0;
        const lngRaw =
          m.position && m.position.x != null
            ? Number(m.position.x)
            : m.lng != null
              ? Number(m.lng)
              : NaN;
        const latRaw =
          m.position && m.position.y != null
            ? Number(m.position.y)
            : m.lat != null
              ? Number(m.lat)
              : NaN;
        const labelName = cleanLabelName(labelNames[typeStr] || labelNames[normalizeTypeKey(typeStr)] || "");

        let entry;
        if (Number.isFinite(lngRaw) && Number.isFinite(latRaw)) {
          entry = {
            id: idNum,
            map_id: mapId,
            label_id: labelId,
            label_name: labelName || typeStr || "",
            lng: round5(lngRaw),
            lat: round5(latRaw),
          };
          withCoords++;
        } else {
          entry = {
            id: idNum,
            map_id: mapId,
            label_id: labelId,
          };
          withoutCoords++;
        }
        byId.set(idNum, entry);

        const typeKey = normalizeTypeKey(typeStr || labelId);
        if (typeKey && labelId > 0) {
          if (!byTypeSets[typeKey]) byTypeSets[typeKey] = new Set();
          byTypeSets[typeKey].add(idStr);
        }
      } else {
        byId.set(idNum, {
          id: idNum,
          map_id: 0,
          label_id: 0,
        });
        withoutCoords++;
      }
    }

    const collected = [...byId.values()].sort((a, b) => a.id - b.id);
    const byType = {};
    for (const [k, set] of Object.entries(byTypeSets)) {
      const arr = [...set].sort((a, b) => Number(a) - Number(b));
      if (arr.length) byType[k] = arr;
    }

    return {
      collected,
      byType,
      stats: {
        catalogSize: markerIndex.size,
        rawFoundCount: rawFound.length,
        withCoords,
        withoutCoords,
        skippedNonNumeric,
        distinctLabels: Object.keys(byType).length,
      },
    };
  }

  // ---------------------------------------------------------------------------
  // Diagnostics (schema / counts only — NO tokens, emails, UIDs, or secrets)
  // ---------------------------------------------------------------------------

  function describeValueShape(v) {
    if (v === null) return "null";
    if (v === undefined) return "undefined";
    if (v instanceof Set) return `Set(${v.size})`;
    if (v instanceof Map) return `Map(${v.size})`;
    if (Array.isArray(v)) return `Array(${v.length})`;
    if (typeof v === "object") return `Obj(${Object.keys(v).length})`;
    return typeof v;
  }

  function sampleMarkerShape(marker) {
    if (!marker || typeof marker !== "object") return null;
    const out = {};
    for (const k of Object.keys(marker).slice(0, 15)) {
      if (SENSITIVE_KEY_RE.test(k)) {
        out[k] = "[redacted]";
      } else if (k === "position" && marker.position && typeof marker.position === "object") {
        out.position = { x: typeof marker.position.x, y: typeof marker.position.y };
      } else {
        out[k] = describeValueShape(marker[k]);
      }
    }
    return out;
  }

  async function diagnose() {
    const { app, stores } = findAppControllerAndStores();
    const state = app ? app.store.getState() : stores.find((s) => s.found instanceof Set || s.mapFound) || null;
    const catalog = getCatalogMarkers(app);
    const labelNames = getLabelNames(app);

    const storeSummary = {};
    if (state && typeof state === "object") {
      for (const k of Object.keys(state).slice(0, 40)) {
        if (SENSITIVE_KEY_RE.test(k)) {
          storeSummary[k] = "[redacted]";
        } else if (INTERESTING_STORE_KEY_RE.test(k) || k === "user" || k === "cloudLoading" || k === "markersComplete") {
          storeSummary[k] = k === "user" ? (state.user ? "signed_in" : "null") : describeValueShape(state[k]);
        }
      }
    }

    let foundPreview = { count: 0, sampleTypes: [] };
    if (state?.found) {
      const ids = extractFoundIds(state.found);
      foundPreview = {
        count: ids.length,
        sampleTypes: [...new Set(ids.slice(0, 20).map((x) => typeof x))],
        numericCount: ids.filter((x) => /^\d+$/.test(String(x).trim())).length,
      };
    }

    return {
      version: VERSION,
      url: typeof location !== "undefined" ? location.href.split("?")[0] : "",
      ready: typeof document !== "undefined" ? document.readyState : "",
      appFound: !!app,
      storesFound: stores.length,
      signedIn: !!state?.user,
      cloudLoading: !!state?.cloudLoading,
      markersComplete: !!state?.markersComplete,
      catalogCount: catalog.length,
      catalogAllProp: Array.isArray(app?.catalog?.all) ? app.catalog.all.length : -1,
      catalogOfficialProp: Array.isArray(app?.catalog?.officialMarkers) ? app.catalog.officialMarkers.length : -1,
      labelNamesCount: Object.keys(labelNames).length,
      markerShape: sampleMarkerShape(catalog[0]),
      foundPreview,
      storeSummary,
    };
  }

  // ---------------------------------------------------------------------------
  // Public API
  // ---------------------------------------------------------------------------

  async function collectProgress() {
    const { app, stores } = findAppControllerAndStores();
    const state =
      (app && app.store.getState()) ||
      stores.find((s) => s.found instanceof Set) ||
      stores.find((s) => s.found) ||
      null;

    const meta = {
      version: VERSION,
      url: typeof location !== "undefined" ? location.href.split("?")[0] : "",
      exportedAt: new Date().toISOString(),
      host: typeof location !== "undefined" ? location.host : "",
      appFound: !!app,
      signedIn: !!state?.user,
      cloudLoading: !!state?.cloudLoading,
      markersComplete: !!state?.markersComplete,
    };

    if (!state) {
      meta.error = "no_app_store";
      return { collected: [], byType: {}, sources: [], total: 0, meta };
    }

    const { collected, byType, stats } = buildCollectedFromState(app, state);
    Object.assign(meta, stats);

    if (collected.length === 0) {
      if (!state.user) meta.error = "not_signed_in";
      else if (state.cloudLoading) meta.error = "cloud_loading";
      else if (!state.markersComplete && stats.catalogSize === 0) meta.error = "markers_loading";
    }

    const sources = collected.length > 0 ? ["react-app-found"] : [];
    return {
      collected,
      byType,
      sources,
      total: collected.length,
      meta,
    };
  }

  /**
   * Export user's collected markers.
   * @param {object} options
   * @param {'collected'|'by_type'|'compact'|'full'} [options.format='collected']
   * @param {boolean} [options.download=true]
   * @param {boolean} [options.copy=true]
   * @param {boolean} [options.postMessage=true]
   * @param {string}  [options.messageType='APPSAMPLE_PROGRESS']
   * @param {string}  [options.filename]
   */
  async function exportProgress(options = {}) {
    const {
      format = "collected",
      download = true,
      copy = true,
      postMessage: doPost = true,
      messageType = "APPSAMPLE_PROGRESS",
      filename,
    } = options;

    const result = await collectProgress();
    const { collected, byType, sources, total, meta } = result;

    let payload;
    if (format === "collected") {
      payload = collected;
    } else if (format === "by_type") {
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
      payload = { meta, sources, total, collected, by_type: byType };
    }

    const text = JSON.stringify(payload, null, 2);

    if (copy) await copyToClipboard(text);
    if (download && total > 0) {
      const name =
        filename ||
        (format === "collected"
          ? defaultCollectedFilename()
          : format === "by_type"
            ? "progress_by_type.json"
            : format === "compact"
              ? "progress_compact.json"
              : "appsample_progress_full.json");
      downloadJson(payload, name);
    }

    if (doPost && typeof window !== "undefined") {
      try {
        window.postMessage({ type: messageType, format, payload, sources, total, meta }, "*");
      } catch (_) {}
      try {
        if (window.ReactNativeWebView && typeof window.ReactNativeWebView.postMessage === "function") {
          window.ReactNativeWebView.postMessage(
            JSON.stringify({ type: messageType, format, payload, sources, total, meta })
          );
        }
      } catch (_) {}
    }

    return { format, payload, sources, total, meta };
  }

  async function quick() {
    const r = await exportProgress({ format: "collected", download: true, copy: true, postMessage: true });
    console.log(
      `[AppSampleExport] v${VERSION} format=collected total=${r.total} withCoords=${r.meta.withCoords || 0} withoutCoords=${r.meta.withoutCoords || 0} sources=${r.sources.join(",") || "none"}`
    );
    return r;
  }

  return {
    VERSION,
    collectProgress,
    exportProgress,
    diagnose,
    quick,
    normalizeTypeKey,
    downloadJson,
  };
});
