/*! Parts of Evangelion UI, MIT: see vendor/eva-ui/LICENSE */
var ea = Object.defineProperty, Ha = Object.defineProperties, Fa = Object.getOwnPropertyDescriptor, Wa = Object.getOwnPropertyDescriptors, Oa = Object.getOwnPropertyNames, Qe = Object.getOwnPropertySymbols;
var na = Object.prototype.hasOwnProperty, fa = Object.prototype.propertyIsEnumerable;
var pa = (e, t, r) => t in e ? ea(e, t, { enumerable: !0, configurable: !0, writable: !0, value: r }) : e[t] = r, Ae = (e, t) => {
  for (var r in t || (t = {}))
    na.call(t, r) && pa(e, r, t[r]);
  if (Qe)
    for (var r of Qe(t))
      fa.call(t, r) && pa(e, r, t[r]);
  return e;
}, aa = (e, t) => Ha(e, Wa(t));
var ta = (e, t) => {
  var r = {};
  for (var i in e)
    na.call(e, i) && t.indexOf(i) < 0 && (r[i] = e[i]);
  if (e != null && Qe)
    for (var i of Qe(e))
      t.indexOf(i) < 0 && fa.call(e, i) && (r[i] = e[i]);
  return r;
};
var qa = (e, t) => {
  for (var r in t)
    ea(e, r, { get: t[r], enumerable: !0 });
}, Ga = (e, t, r, i) => {
  if (t && typeof t == "object" || typeof t == "function")
    for (let p of Oa(t))
      !na.call(e, p) && p !== r && ea(e, p, { get: () => t[p], enumerable: !(i = Fa(t, p)) || i.enumerable });
  return e;
};
var _a = (e) => Ga(ea({}, "__esModule", { value: !0 }), e);

// vendor/eva-ui/src/index.ts
var ut = {};
qa(ut, {
  EvaAlertFlash: () => Ta,
  EvaAreaChart: () => Ra,
  EvaBarChart: () => Ba,
  EvaLevelBars: () => $a,
  EvaLineChart: () => Ca,
  EvaShell: () => xa,
  EvaStatTile: () => Sa,
  EvaStatusPlate: () => Aa,
  EvaWaveform: () => Ea
});
module.exports = _a(ut);

// vendor/eva-ui/src/theme.tsx
var he = require("react"), va = require("react/jsx-runtime");
var ia = {
  original: {
    bg: "#060405",
    cross: "rgba(244, 232, 220, 0.72)",
    crossWidth: 1.2,
    back: "rgba(175, 22, 16, 0.42)",
    main: ["rgba(72, 124, 255, 0.9)", "rgba(216, 78, 180, 0.9)", "rgba(248, 96, 36, 0.92)"],
    dummy: ["rgba(94, 227, 155, 0.92)", "rgba(50, 232, 216, 0.85)"],
    trim: ["rgba(240, 110, 52, 0.65)", "rgba(227, 28, 24, 0.92)"],
    strand: 1,
    rail: "#f4e8dc",
    railHeight: 3,
    scale: "#f4e8dc",
    font: '700 11px "Barlow Condensed", sans-serif'
  },
  modern: {
    bg: "transparent",
    cross: "rgba(159, 159, 169, 0.5)",
    crossWidth: 1,
    back: "rgba(126, 31, 16, 0.5)",
    main: ["rgba(90, 105, 196, 0.85)", "rgba(232, 68, 31, 0.8)", "rgba(213, 180, 101, 0.9)"],
    dummy: ["rgba(158, 156, 150, 0.85)", "rgba(216, 212, 204, 0.8)"],
    trim: ["rgba(130, 107, 58, 0.8)", "rgba(224, 54, 28, 0.95)"],
    strand: 0.6,
    rail: "#8c2810",
    railHeight: 1,
    scale: "#9f9fa9",
    font: "500 9px {wide}, sans-serif"
  },
  mono: {
    bg: "transparent",
    cross: "rgba(156, 156, 156, 0.5)",
    crossWidth: 1,
    back: "rgba(70, 70, 70, 0.6)",
    main: ["rgba(110, 110, 110, 0.9)", "rgba(170, 170, 170, 0.85)", "rgba(240, 240, 240, 0.92)"],
    dummy: ["rgba(140, 140, 140, 0.85)", "rgba(220, 220, 220, 0.8)"],
    trim: ["rgba(138, 138, 138, 0.8)", "rgba(255, 255, 255, 0.95)"],
    strand: 0.6,
    rail: "#6a6a6a",
    railHeight: 1,
    scale: "#9c9c9c",
    font: "500 9px {wide}, sans-serif"
  }
}, ma = (0, he.createContext)("original"), ha = ma.Provider, ga = () => (0, he.useContext)(ma);
var Va = (0, he.createContext)(null);
function ba({
  enabled: e,
  defaultEnabled: t = !0,
  onEnabledChange: r,
  children: i
}) {
  let [p, E] = (0, he.useState)(t), n = e != null ? e : p, N = (0, he.useCallback)(
    ($) => {
      e === void 0 && E($), r == null || r($);
    },
    [e, r]
  ), y = (0, he.useCallback)(() => {
    N(!n);
  }, [n, N]), T = (0, he.useMemo)(
    () => ({ enabled: n, setEnabled: N, toggle: y }),
    [n, N, y]
  );
  return /* @__PURE__ */ (0, va.jsx)(Va.Provider, { value: T, children: i });
}

// vendor/eva-ui/src/shell.tsx
var Ge = require("react/jsx-runtime");
function xa({
  theme: e = "original",
  postProcessing: t = !0,
  className: r,
  children: i
}) {
  return /* @__PURE__ */ (0, Ge.jsx)("div", { className: `eva-root ${""}`, children: /* @__PURE__ */ (0, Ge.jsx)(
    "div",
    {
      className: r ? `eu-shell ${r}` : "eu-shell",
      "data-theme": e === "original" ? "amber" : e,
      "data-fui": e === "original" ? void 0 : "",
      "data-halation": !t || e === "mono" ? "off" : "on",
      children: /* @__PURE__ */ (0, Ge.jsx)(ha, { value: e, children: /* @__PURE__ */ (0, Ge.jsx)(ba, { enabled: t, children: i }) })
    }
  ) });
}

// vendor/eva-ui/src/waveform.tsx
var we = require("react");

// vendor/eva-ui/src/post-sync.ts
var ya = /* @__PURE__ */ new Map(), sa = /* @__PURE__ */ new Set(), Xa = /* @__PURE__ */ new Set(), Ua = /* @__PURE__ */ new Set();
function wa(e, t) {
  return ya.set(e, t), sa.add(e), Xa.forEach((r) => r()), () => {
    ya.delete(e), sa.delete(e);
  };
}
function ka(e) {
  sa.add(e), Ua.forEach((t) => t());
}

// vendor/eva-ui/src/waveform.tsx
var oe = require("react/jsx-runtime"), Na = (e) => e === void 0 ? [] : typeof e == "string" ? [e, e] : e, Ya = (e) => e === void 0 ? [] : typeof e == "string" ? [e, e, e] : e;
function Ka(e) {
  if (!e) return {};
  let t = {
    "--wf-bg": e.background,
    "--wf-grid": e.grid,
    "--wf-back": e.carrier,
    "--wf-rail": e.rail,
    "--wf-scale": e.scale
  }, [r, i, p] = Ya(e.signal), [E, n] = Na(e.offset), [N, y] = Na(e.reference);
  return Object.assign(t, {
    "--wf-main-1": r,
    "--wf-main-2": i,
    "--wf-main-3": p,
    "--wf-offset": E,
    "--wf-offset-alert": n,
    "--wf-ref-1": N,
    "--wf-ref-2": y
  }), Object.fromEntries(Object.entries(t).filter((T) => !!T[1]));
}
function Za(e, t) {
  let r = getComputedStyle(e), i = (E, n) => r.getPropertyValue(E).trim() || n, p = r.getPropertyValue("--eva-wide").trim() || "sans-serif";
  return {
    crossWidth: t.crossWidth,
    strand: t.strand,
    railHeight: t.railHeight,
    bg: i("--wf-bg", t.bg),
    cross: i("--wf-grid", t.cross),
    back: i("--wf-back", t.back),
    signal: [i("--wf-main-1", t.main[0]), i("--wf-main-2", t.main[1]), i("--wf-main-3", t.main[2])],
    ref: [i("--wf-ref-1", t.dummy[0]), i("--wf-ref-2", t.dummy[1])],
    offset: [i("--wf-offset", t.trim[0]), i("--wf-offset-alert", t.trim[1])],
    rail: i("--wf-rail", t.rail),
    scale: i("--wf-scale", t.scale),
    font: i("--wf-font", t.font).replace("{wide}", p)
  };
}
var la = (e) => e > 0 ? `+${e}` : `${e}`;
function Ja(e, t, r) {
  switch (e) {
    case "offset":
      return r ? `var(--wf-offset-alert, ${t.trim[1]})` : `var(--wf-offset, ${t.trim[0]})`;
    case "carrier":
      return `var(--wf-back, ${t.back})`;
    case "reference":
      return `var(--wf-ref-1, ${t.dummy[0]})`;
    default:
      return `var(--wf-main-2, ${t.main[1]})`;
  }
}
function Ea({
  phase: e = 12,
  tolerance: t = 22,
  reference: r = !1,
  amplitude: i = 0.36,
  speed: p = 1,
  cycles: E = 1.25,
  paused: n = !1,
  axis: N = !0,
  ticks: y,
  grid: T = !0,
  rails: $ = !0,
  title: K,
  subtitle: F,
  readout: A,
  legend: W,
  header: Q = !0,
  colors: O,
  height: Z,
  ariaLabel: v,
  className: ee,
  style: H
}) {
  var V, D, o, ie, de;
  let j = (0, we.useRef)(null), P = (0, we.useRef)(null), B = (0, we.useRef)(null), ae = ga(), u = ia[ae], z = {
    phase: e,
    tolerance: t,
    reference: r,
    amplitude: i,
    speed: p,
    cycles: E,
    paused: n,
    axis: N,
    grid: T,
    rails: $,
    tickMin: (V = y == null ? void 0 : y.min) != null ? V : -5,
    tickMax: (D = y == null ? void 0 : y.max) != null ? D : 5,
    tickStep: (o = y == null ? void 0 : y.step) != null ? o : 1,
    tickFormat: (ie = y == null ? void 0 : y.format) != null ? ie : la,
    theme: ae,
    colorKey: JSON.stringify(O != null ? O : null)
  }, f = (0, we.useRef)(z), Y = (0, we.useRef)(() => {
  });
  (0, we.useEffect)(() => {
    f.current = z;
  }), (0, we.useEffect)(() => {
    let re = j.current, a = P.current, m = B.current;
    if (!re || !a || !m) return;
    let s = m.getContext("2d");
    if (!s) return;
    let J = window.matchMedia("(prefers-reduced-motion: reduce)"), ce = J.matches, q = 600, G = 240, ue = 1, X = null, R = 0, C = () => {
      X = Za(re, ia[f.current.theme]), R = performance.now();
    }, pe = !0, fe = !document.hidden, U = 0, ke = 0, me = 0, Le = (ve) => {
      let L = f.current;
      (!X || performance.now() - R > 1e3) && C();
      let I = X;
      s.save(), s.setTransform(ue, 0, 0, ue, 0, 0), s.clearRect(0, 0, q, G), I.bg !== "transparent" && (s.fillStyle = I.bg, s.fillRect(0, 0, q, G));
      let Ie = L.rails ? 24 : 12, Te = G - (L.axis ? 30 : L.rails ? 14 : 12), $e = (Ie + Te) * 0.5, We = (Te - Ie) * Math.max(0, Math.min(0.5, L.amplitude)), Ke = L.reference ? 0 : L.phase / 50 * 1.15, Ze = Math.PI * 2 * L.cycles;
      if (L.grid) {
        s.strokeStyle = I.cross, s.lineWidth = I.crossWidth;
        for (let se = 1; se <= 4; se++) {
          let h = q * se / 5;
          for (let g of [Ie + 20, $e, Te - 20])
            s.beginPath(), s.moveTo(h - 6, g), s.lineTo(h + 6, g), s.moveTo(h, g - 6), s.lineTo(h, g + 6), s.stroke();
        }
      }
      let Ce = (se, h, g, _, le) => {
        for (let Se = 0; Se < _; Se++) {
          let Oe = Se / Math.max(1, _ - 1);
          s.beginPath();
          for (let Pe = 0; Pe <= 96; Pe++) {
            let He = Pe / 96, qe = $e + Math.sin(He * Ze - ve * 1.55 + se + Oe * 1.25) * We;
            Pe === 0 ? s.moveTo(He * q, qe) : s.lineTo(He * q, qe);
          }
          s.strokeStyle = h(Oe), s.lineWidth = g * I.strand, s.stroke();
        }
        if (le > 0) {
          s.lineWidth = 1;
          for (let Se = 0; Se <= 96; Se += le) {
            let Oe = Se / 96, Pe = Oe * Ze - ve * 1.55 + se, He = $e + Math.sin(Pe) * We, qe = $e + Math.sin(Pe + 1.25) * We;
            s.strokeStyle = h(0.5), s.beginPath(), s.ellipse(Oe * q, (He + qe) * 0.5, 6, Math.max(3, Math.abs(qe - He) * 0.5), 0, 0, Math.PI * 2), s.stroke();
          }
        }
      };
      if (Ce(1.9 + Ke * 0.7, () => I.back, 1.6, 5, 0), L.reference ? Ce(0, (se) => se < 0.5 ? I.ref[0] : I.ref[1], 1.5, 10, 6) : (Ce(0, (se) => se < 0.35 ? I.signal[0] : se < 0.7 ? I.signal[1] : I.signal[2], 1.5, 11, 5), Ce(Ke + 0.35, () => Math.abs(L.phase) > L.tolerance ? I.offset[1] : I.offset[0], 1.3, 6, 0)), L.rails && (s.fillStyle = I.rail, s.fillRect(0, Ie - 2, q, I.railHeight), s.fillRect(0, Te - 1, q, I.railHeight)), L.axis && L.tickStep > 0 && L.tickMax > L.tickMin) {
        s.fillStyle = I.scale, s.strokeStyle = I.scale, s.font = I.font, s.textAlign = "center", s.textBaseline = "top";
        let se = Math.min(200, Math.floor((L.tickMax - L.tickMin) / L.tickStep + 1e-9));
        for (let h = 0; h <= se; h++) {
          let g = +(L.tickMin + h * L.tickStep).toFixed(6), _ = q * (0.06 + (g - L.tickMin) / (L.tickMax - L.tickMin) * 0.88), le = g === 0;
          s.lineWidth = le ? 2 : 1.2, s.beginPath(), s.moveTo(_, Te + 2), s.lineTo(_, Te + (le ? 10 : 6)), s.stroke(), s.fillText(L.tickFormat(g), _, Te + 11);
        }
      }
      s.restore(), ka(m);
    }, Ne = () => !ce && !f.current.paused && f.current.speed !== 0, Xe = (ve) => {
      if (U = 0, !pe || !fe) return;
      let L = me === 0 ? 0.016 : Math.min(0.08, (ve - me) / 1e3);
      me = ve, Ne() && (ke += L * f.current.speed), Le(ke), Ne() && (U = requestAnimationFrame(Xe));
    }, Ee = () => {
      !pe || !fe || (me = 0, Ne() ? U || (U = requestAnimationFrame(Xe)) : Le(ke));
    }, Me = () => {
      U && (cancelAnimationFrame(U), U = 0);
    }, je = () => {
      q = Math.max(80, a.clientWidth), G = Math.max(60, a.clientHeight), ue = Math.min(window.devicePixelRatio || 1, 2), m.width = Math.round(q * ue), m.height = Math.round(G * ue), pe && fe && Le(ke);
    };
    je();
    let Fe = new ResizeObserver(je);
    Fe.observe(a), Y.current = () => {
      C(), U || Ee();
    };
    let Ue = (ve) => {
      ce = ve.matches, Me(), Ee();
    };
    J.addEventListener("change", Ue);
    let Ye = new IntersectionObserver(
      (ve) => {
        var L, I;
        pe = (I = (L = ve[0]) == null ? void 0 : L.isIntersecting) != null ? I : !0, pe ? Ee() : Me();
      },
      { threshold: 0.02 }
    );
    Ye.observe(a);
    let ye = () => {
      fe = !document.hidden, fe ? Ee() : Me();
    };
    document.addEventListener("visibilitychange", ye);
    let Be = wa(m, () => Le(ke));
    return Ee(), () => {
      Me(), Be(), Y.current = () => {
      }, Ye.disconnect(), Fe.disconnect(), document.removeEventListener("visibilitychange", ye), J.removeEventListener("change", Ue);
    };
  }, []), (0, we.useEffect)(() => {
    Y.current();
  }, [e, t, r, i, p, E, n, N, T, $, z.tickMin, z.tickMax, z.tickStep, ae, z.colorKey]);
  let l = A === !0 ? { label: "PHASE", value: la(e) } : A ? { label: A.label, value: (de = A.value) != null ? de : la(e), unit: A.unit } : null, b = Q && (K != null || F != null || l != null), d = W === !0 ? r ? [{ label: "REFERENCE", tone: "reference" }, { label: "CARRIER", tone: "carrier" }] : [{ label: "SIGNAL", tone: "signal" }, { label: "OFFSET", tone: "offset" }, { label: "CARRIER", tone: "carrier" }] : Array.isArray(W) ? W : [], w = b || d.length > 0, k = !r && Math.abs(e) > t, te = v != null ? v : typeof K == "string" ? `${K}: live waveform` : "Live dual-phase waveform";
  return /* @__PURE__ */ (0, oe.jsxs)(
    "div",
    {
      ref: j,
      className: ["eu-wf", ee].filter(Boolean).join(" "),
      "data-chrome": w || void 0,
      "data-alert": k || void 0,
      style: Ae(Ae({}, Ka(O)), H),
      children: [
        b && /* @__PURE__ */ (0, oe.jsxs)("div", { className: "eu-wf-head", children: [
          (K != null || F != null) && /* @__PURE__ */ (0, oe.jsxs)("div", { className: "eu-wf-titles", children: [
            K != null && /* @__PURE__ */ (0, oe.jsx)("div", { className: "eu-wf-title", children: K }),
            F != null && /* @__PURE__ */ (0, oe.jsx)("div", { className: "eu-wf-sub", children: F })
          ] }),
          l && /* @__PURE__ */ (0, oe.jsxs)("div", { className: "eu-wf-readout", "aria-live": "polite", children: [
            l.label != null && /* @__PURE__ */ (0, oe.jsx)("span", { className: "eu-wf-readout-lbl", children: l.label }),
            /* @__PURE__ */ (0, oe.jsxs)("span", { className: "eu-wf-readout-val", children: [
              l.value,
              l.unit != null && /* @__PURE__ */ (0, oe.jsx)("small", { children: l.unit })
            ] })
          ] })
        ] }),
        /* @__PURE__ */ (0, oe.jsx)("div", { ref: P, className: "eu-wf-plot", style: Z != null ? { height: Z, flex: "none" } : void 0, children: /* @__PURE__ */ (0, oe.jsx)("canvas", { ref: B, className: "eu-wf-canvas", "data-bloom": !0, role: "img", "aria-label": te }) }),
        d.length > 0 && /* @__PURE__ */ (0, oe.jsx)("div", { className: "eu-wf-legend", children: d.map((re, a) => {
          var m, s;
          return /* @__PURE__ */ (0, oe.jsxs)("span", { children: [
            /* @__PURE__ */ (0, oe.jsx)("i", { style: { background: (s = re.color) != null ? s : Ja((m = re.tone) != null ? m : "signal", u, k) }, "aria-hidden": !0 }),
            re.label
          ] }, a);
        }) })
      ]
    }
  );
}

// vendor/eva-ui/src/alert-flash.tsx
var _e = require("react"), Ma = require("react-dom");
var M = require("react/jsx-runtime"), Qa = {
  emergency: { word: "EMERGENCY", jp: "\u975E\u5E38\u4E8B\u614B", tag: "EMERGENCY", speed: 0.55, rate: 2 },
  danger: { word: "DANGER", jp: "\u5371\u967A", tag: "ALERT", speed: 0.18, rate: 2 },
  alert: { word: "ALERT", jp: "\u8B66\u5831", tag: "CAUTION", speed: 0.3, rate: 1 }
}, et = 3, at = () => () => {
};
function Ta({
  variant: e = "emergency",
  open: t = !0,
  word: r,
  jp: i,
  tag: p,
  speed: E,
  align: n = "marquee",
  rate: N,
  duration: y,
  onDone: T,
  contained: $ = !1,
  className: K,
  style: F
}) {
  var z;
  let A = Qa[e], W = r != null ? r : A.word, Q = i != null ? i : A.jp, O = p != null ? p : A.tag, Z = Math.max(0, E != null ? E : A.speed), v = Math.min(et, Math.max(0.2, N != null ? N : A.rate)), ee = (0, _e.useSyncExternalStore)(at, () => !0, () => !1);
  if ((0, _e.useEffect)(() => {
    if (!t || !y) return;
    let f = window.setTimeout(() => T == null ? void 0 : T(), y);
    return () => window.clearTimeout(f);
  }, [t, y, T]), (0, _e.useEffect)(() => {
    if (!t || $) return;
    let f = document.documentElement, Y = f.style.overflow;
    f.style.overflow = "hidden";
    let l = (b) => {
      b.key === "Escape" && (T == null || T());
    };
    return window.addEventListener("keydown", l), () => {
      f.style.overflow = Y, window.removeEventListener("keydown", l);
    };
  }, [t, $, T]), !t) return null;
  let H = Ae({
    "--af-blink": `${(1 / v).toFixed(3)}s`,
    "--af-scroll": Z > 0 ? `${(1 / Z).toFixed(3)}s` : "0s"
  }, F), j = n === "center", P = Array.from({ length: j ? 1 : 6 }, (f, Y) => /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-word", "data-bloom": "text", children: W }, Y)), B = (f) => Array.from({ length: f }, (Y, l) => /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-plate", "data-bloom": "text", children: Q }, l)), ae = /* @__PURE__ */ (0, M.jsxs)(
    "div",
    {
      className: ["eu-af", K].filter(Boolean).join(" "),
      "data-variant": e,
      "data-contained": $ ? "" : void 0,
      "data-bloom-cover": $ ? void 0 : "",
      "data-still": Z === 0 || j ? "" : void 0,
      "data-align": j ? "center" : void 0,
      role: "alert",
      "aria-label": `${W} ${Q}`,
      style: H,
      children: [
        e === "emergency" && /* @__PURE__ */ (0, M.jsxs)(M.Fragment, { children: [
          /* @__PURE__ */ (0, M.jsxs)("div", { className: "eu-af-row eu-af-row-top", children: [
            /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-chev eu-af-blinker", "data-dir": "up" }),
            /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-plates eu-af-drift-r", children: B(8) })
          ] }),
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-band", "data-bloom": !0, children: /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-track", children: P }) }),
          /* @__PURE__ */ (0, M.jsxs)("div", { className: "eu-af-row eu-af-row-bot", children: [
            /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-chev eu-af-blinker", "data-dir": "down" }),
            /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-plates eu-af-drift-r", children: B(8) })
          ] })
        ] }),
        e === "danger" && /* @__PURE__ */ (0, M.jsxs)(M.Fragment, { children: [
          /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-tag eu-af-blinker", "data-corner": "tl", children: O }),
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-plates eu-af-plates-solo", children: B(1) }),
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-band", "data-bloom": !0, children: /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-blinker", children: /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-track", children: P }) }) }),
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-plates eu-af-plates-solo", children: B(1) }),
          /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-tag eu-af-blinker", "data-corner": "br", children: O })
        ] }),
        e === "alert" && /* @__PURE__ */ (0, M.jsxs)(M.Fragment, { children: [
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-tape", "data-dir": "in", "data-bloom": !0, children: /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-diamond", "data-bloom": !0 }) }),
          /* @__PURE__ */ (0, M.jsxs)("div", { className: "eu-af-band", "data-bloom": !0, children: [
            /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-fader", children: /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-track", children: P }) }),
            /* @__PURE__ */ (0, M.jsxs)("div", { className: "eu-af-caution", "aria-hidden": !0, children: [
              /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-caution-bar", "data-bloom": !0 }),
              /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-caution-tag", "data-bloom": "text", children: O })
            ] })
          ] }),
          /* @__PURE__ */ (0, M.jsx)("div", { className: "eu-af-tape", "data-dir": "in", "data-bloom": !0, children: /* @__PURE__ */ (0, M.jsx)("span", { className: "eu-af-diamond", "data-bloom": !0 }) })
        ] })
      ]
    }
  );
  if ($) return ae;
  if (!ee) return null;
  let u = (z = document.querySelector(".eu-shell")) != null ? z : document.body;
  return (0, Ma.createPortal)(ae, u);
}

// vendor/eva-ui/src/sync/stat-tile.tsx
var ge = require("react/jsx-runtime");
function Sa(y) {
  var T = y, { label: e, labelJp: t, value: r, unit: i, caption: p, tone: E = "default", className: n } = T, N = ta(T, ["label", "labelJp", "value", "unit", "caption", "tone", "className"]);
  return /* @__PURE__ */ (0, ge.jsxs)("div", aa(Ae({}, N), { className: ["eu-sync-ro", "eu-sync-part", n].filter(Boolean).join(" "), "data-tone": E, children: [
    e != null || t != null ? /* @__PURE__ */ (0, ge.jsxs)("span", { className: "eu-sync-ro-k", children: [
      e,
      t != null ? /* @__PURE__ */ (0, ge.jsxs)(ge.Fragment, { children: [
        e != null ? " " : null,
        /* @__PURE__ */ (0, ge.jsx)("i", { children: t })
      ] }) : null
    ] }) : null,
    r != null || i != null ? /* @__PURE__ */ (0, ge.jsxs)("span", { className: "eu-sync-ro-v", "data-bloom": "text", children: [
      r != null ? /* @__PURE__ */ (0, ge.jsx)("b", { children: r }) : null,
      i != null ? /* @__PURE__ */ (0, ge.jsx)("small", { children: i }) : null
    ] }) : null,
    p != null ? /* @__PURE__ */ (0, ge.jsx)("span", { className: "eu-sync-ro-sub", children: p }) : null
  ] }));
}

// vendor/eva-ui/src/sync/status-plate.tsx
var ze = require("react/jsx-runtime"), tt = {
  neutral: "STANDBY",
  ok: "NOMINAL",
  warn: "WARNING",
  alert: "ALERT"
};
function Aa(n) {
  var N = n, { tone: e = "neutral", label: t, labelJp: r, live: i = !0, className: p } = N, E = ta(N, ["tone", "label", "labelJp", "live", "className"]);
  let y = t === void 0 ? tt[e] : t;
  return /* @__PURE__ */ (0, ze.jsxs)(
    "div",
    aa(Ae({
      role: i ? "status" : void 0,
      "aria-live": i ? "polite" : void 0
    }, E), {
      className: ["eu-sync-plate", "eu-sync-part", p].filter(Boolean).join(" "),
      "data-tone": e,
      children: [
        y,
        r != null ? /* @__PURE__ */ (0, ze.jsxs)(ze.Fragment, { children: [
          y != null ? " " : null,
          /* @__PURE__ */ (0, ze.jsx)("i", { children: r })
        ] }) : null
      ]
    })
  );
}

// vendor/eva-ui/src/area-chart.tsx
var xe = require("react");
var S = require("react/jsx-runtime");
function rt(e) {
  let t = e.length;
  if (t < 2) return "";
  if (t === 2) return `M${e[0][0]},${e[0][1]}L${e[1][0]},${e[1][1]}`;
  let r = [], i = [];
  for (let n = 0; n < t - 1; n++)
    r.push(e[n + 1][0] - e[n][0]), i.push((e[n + 1][1] - e[n][1]) / (r[n] || 1));
  let p = [i[0]];
  for (let n = 1; n < t - 1; n++) p.push(i[n - 1] * i[n] <= 0 ? 0 : (i[n - 1] + i[n]) / 2);
  p.push(i[t - 2]);
  for (let n = 0; n < t - 1; n++) {
    if (i[n] === 0) {
      p[n] = 0, p[n + 1] = 0;
      continue;
    }
    let N = p[n] / i[n], y = p[n + 1] / i[n], T = N * N + y * y;
    if (T > 9) {
      let $ = 3 / Math.sqrt(T);
      p[n] = $ * N * i[n], p[n + 1] = $ * y * i[n];
    }
  }
  let E = `M${e[0][0].toFixed(1)},${e[0][1].toFixed(1)}`;
  for (let n = 0; n < t - 1; n++) {
    let N = r[n] / 3;
    E += `C${(e[n][0] + N).toFixed(1)},${(e[n][1] + p[n] * N).toFixed(1)} ${(e[n + 1][0] - N).toFixed(1)},${(e[n + 1][1] - p[n + 1] * N).toFixed(1)} ${e[n + 1][0].toFixed(1)},${e[n + 1][1].toFixed(1)}`;
  }
  return E;
}
function Ve(e, t) {
  if (t === "natural") return rt(e);
  if (t === "step") {
    let r = `M${e[0][0].toFixed(1)},${e[0][1].toFixed(1)}`;
    for (let i = 1; i < e.length; i++) {
      let p = (e[i - 1][0] + e[i][0]) / 2;
      r += `H${p.toFixed(1)}V${e[i][1].toFixed(1)}`;
    }
    return r + `H${e[e.length - 1][0].toFixed(1)}`;
  }
  return e.map((r, i) => `${i ? "L" : "M"}${r[0].toFixed(1)},${r[1].toFixed(1)}`).join("");
}
function ot(e, t, r) {
  let i = Ve(e, r), p = Ve([...t].reverse(), r).replace(/^M/, "L");
  return `${i}${p}Z`;
}
var De = (e) => {
  if (e <= 0) return 1;
  let t = Math.pow(10, Math.floor(Math.log10(e))), r = e / t;
  return (r <= 1 ? 1 : r <= 2 ? 2 : r <= 2.5 ? 2.5 : r <= 5 ? 5 : 10) * t;
};
function Ra({
  data: e,
  xKey: t,
  series: r,
  curve: i = "natural",
  stacked: p = !1,
  expanded: E = !1,
  axes: n = !1,
  legend: N = !1,
  height: y = 220,
  title: T,
  titleJp: $,
  description: K,
  footer: F,
  footerNote: A,
  ranges: W,
  formatX: Q = (v) => String(v),
  formatY: O = (v) => Math.abs(v) >= 1e3 ? `${(v / 1e3).toFixed(1)}k` : String(Math.round(v)),
  className: Z
}) {
  let v = (0, xe.useRef)(null), [ee, H] = (0, xe.useState)(560), [j, P] = (0, xe.useState)(null), [B, ae] = (0, xe.useState)(W ? W[0].points : 0);
  (0, xe.useEffect)(() => {
    let d = v.current;
    if (!d) return;
    let w = new ResizeObserver(([k]) => H(Math.max(240, Math.round(k.contentRect.width))));
    return w.observe(d), () => w.disconnect();
  }, []);
  let u = (0, xe.useMemo)(() => B ? e.slice(-B) : e, [e, B]), z = p || E, f = (0, xe.useMemo)(() => {
    let d = n ? 40 : 8, w = 8, k = 10, te = 26, V = ee, D = y, o = V - d - w, ie = D - k - te, de = u.length, re = u.map((X, R) => d + (de > 1 ? R * o / (de - 1) : o / 2)), a = u.map((X) => r.map((R) => Number(X[R.key]) || 0)), m = a.map((X) => X.reduce((R, C) => R + C, 0)), s = 0;
    a.forEach((X, R) => {
      s = Math.max(s, z ? m[R] : Math.max(...X));
    });
    let J = E ? 1 : De(s * 1.05), ce = (X) => k + ie - X / J * ie, q = r.map((X, R) => {
      let C = [], pe = [];
      return a.forEach((fe, U) => {
        let ke = E ? 1 / (m[U] || 1) : 1, me = z ? fe.slice(0, R).reduce((Le, Ne) => Le + Ne, 0) * ke : 0;
        C.push([re[U], ce(me + fe[R] * ke)]), pe.push([re[U], ce(me)]);
      }), { top: C, base: pe };
    }), G = Array.from({ length: 5 }, (X, R) => J * R / 4), ue = Math.max(1, Math.ceil(de / Math.max(2, Math.floor(o / 72))));
    return { W: V, H: D, padL: d, padT: k, ih: ie, iw: o, xs: re, y: ce, ticks: G, bands: q, vals: a, tot: m, every: ue };
  }, [u, r, ee, y, n, z, E]), Y = (d) => {
    let w = d.currentTarget.getBoundingClientRect(), k = d.clientX - w.left, te = 0, V = 1 / 0;
    f.xs.forEach((D, o) => {
      let ie = Math.abs(D - k);
      ie < V && (V = ie, te = o);
    }), P(te);
  }, l = j != null ? f.xs[j] : 0, b = j != null && l > f.W * 0.62;
  return /* @__PURE__ */ (0, S.jsxs)("div", { className: ["eu-ac", Z].filter(Boolean).join(" "), children: [
    (T || W) && /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-head", children: [
      /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-titles", children: [
        T && /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-title", children: [
          T,
          $ && /* @__PURE__ */ (0, S.jsx)("span", { className: "eu-ac-jp", children: $ })
        ] }),
        K && /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-desc", children: K })
      ] }),
      W && /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-ranges", role: "group", "aria-label": "Range", children: W.map((d) => /* @__PURE__ */ (0, S.jsx)(
        "button",
        {
          type: "button",
          className: "eu-ac-range",
          "aria-pressed": B === d.points,
          onClick: () => ae(d.points),
          children: d.label
        },
        d.label
      )) })
    ] }),
    /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-plot", ref: v, children: [
      /* @__PURE__ */ (0, S.jsxs)(
        "svg",
        {
          width: f.W,
          height: f.H,
          viewBox: `0 0 ${f.W} ${f.H}`,
          "data-bloom": !0,
          onPointerMove: Y,
          onPointerLeave: () => P(null),
          role: "img",
          "aria-label": T != null ? T : "Area chart",
          children: [
            f.ticks.map((d, w) => /* @__PURE__ */ (0, S.jsx)("line", { className: "eu-ac-grid", x1: f.padL, x2: f.W - 8, y1: f.y(d), y2: f.y(d) }, w)),
            n && f.ticks.map((d, w) => /* @__PURE__ */ (0, S.jsx)("text", { className: "eu-ac-tick", x: f.padL - 8, y: f.y(d), textAnchor: "end", dominantBaseline: "central", children: E ? `${Math.round(d * 100)}%` : O(d) }, w)),
            u.map(
              (d, w) => w % f.every === 0 ? /* @__PURE__ */ (0, S.jsx)("text", { className: "eu-ac-tick", x: f.xs[w], y: f.H - 8, textAnchor: w === 0 ? "start" : "middle", children: Q(d[t]) }, w) : null
            ),
            f.bands.map((d, w) => {
              var k;
              return /* @__PURE__ */ (0, S.jsxs)("g", { className: "eu-ac-series", "data-tone": (k = r[w].tone) != null ? k : ["amber", "blue", "red", "mint"][w % 4], children: [
                /* @__PURE__ */ (0, S.jsx)("path", { className: "eu-ac-area", d: ot(d.top, d.base, i) }),
                /* @__PURE__ */ (0, S.jsx)("path", { className: "eu-ac-line", d: Ve(d.top, i) })
              ] }, r[w].key);
            }),
            j != null && /* @__PURE__ */ (0, S.jsxs)("g", { className: "eu-ac-cursor", children: [
              /* @__PURE__ */ (0, S.jsx)("line", { x1: l, x2: l, y1: f.padT, y2: f.padT + f.ih }),
              f.bands.map((d, w) => {
                var k;
                return /* @__PURE__ */ (0, S.jsx)("circle", { cx: l, cy: d.top[j][1], r: 3.5, "data-tone": (k = r[w].tone) != null ? k : ["amber", "blue", "red", "mint"][w % 4] }, w);
              })
            ] })
          ]
        }
      ),
      j != null && /* @__PURE__ */ (0, S.jsxs)(
        "div",
        {
          className: "eu-ac-tip",
          style: b ? { right: f.W - l + 12 } : { left: l + 12 },
          children: [
            /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-tip-x", children: Q(u[j][t]) }),
            r.map((d, w) => {
              var k;
              return /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-tip-row", "data-tone": (k = d.tone) != null ? k : ["amber", "blue", "red", "mint"][w % 4], children: [
                /* @__PURE__ */ (0, S.jsx)("i", {}),
                /* @__PURE__ */ (0, S.jsx)("span", { children: d.label }),
                /* @__PURE__ */ (0, S.jsx)("b", { children: E ? `${Math.round(f.vals[j][w] / (f.tot[j] || 1) * 100)}%` : O(f.vals[j][w]) })
              ] }, d.key);
            })
          ]
        }
      )
    ] }),
    N && /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-legend", children: r.map((d, w) => {
      var k;
      return /* @__PURE__ */ (0, S.jsxs)("span", { "data-tone": (k = d.tone) != null ? k : ["amber", "blue", "red", "mint"][w % 4], children: [
        /* @__PURE__ */ (0, S.jsx)("i", {}),
        d.label
      ] }, d.key);
    }) }),
    (F || A) && /* @__PURE__ */ (0, S.jsxs)("div", { className: "eu-ac-foot", children: [
      F && /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-foot-main", children: F }),
      A && /* @__PURE__ */ (0, S.jsx)("div", { className: "eu-ac-foot-note", children: A })
    ] })
  ] });
}

// vendor/eva-ui/src/line-chart.tsx
var Re = require("react");
var x = require("react/jsx-runtime"), La = ["amber", "mint", "blue", "red"], ra = (e, t) => {
  var r;
  return (r = e.tone) != null ? r : La[t % La.length];
};
function Ca({
  data: e,
  xKey: t,
  series: r,
  curve: i = "natural",
  limit: p,
  alarm: E = ["NEAR LIMIT", "DANGER"],
  status: n,
  ticks: N = 6,
  max: y,
  dots: T = !1,
  legend: $ = !1,
  height: K = 260,
  title: F,
  titleJp: A,
  description: W,
  footer: Q,
  footerNote: O,
  formatX: Z = (H) => String(H),
  formatY: v = (H) => Math.abs(H) >= 1e3 ? `${(H / 1e3).toFixed(1)}k` : Number.isInteger(H) ? String(H) : H.toFixed(1),
  className: ee
}) {
  let H = (0, Re.useRef)(null), [j, P] = (0, Re.useState)(560), [B, ae] = (0, Re.useState)(null);
  (0, Re.useEffect)(() => {
    let l = H.current;
    if (!l) return;
    let b = new ResizeObserver(([d]) => P(Math.max(240, Math.round(d.contentRect.width))));
    return b.observe(l), () => b.disconnect();
  }, []);
  let u = (0, Re.useMemo)(() => {
    let k = j, te = K, V = k - 46 - 10, D = te - 10 - 26, o = 10 + D, ie = e.length, de = e.map((R, C) => 46 + (ie > 1 ? C * V / (ie - 1) : V / 2)), re = e.map((R) => r.map((C) => Number(R[C.key]) || 0)), a = y != null ? y : De(Math.max(1, p != null ? p : 0, ...re.flat()) * 1.05), m = (R) => o - Math.min(R, a) / a * D, s = r.map((R, C) => re.map((pe, fe) => [de[fe], m(pe[C])])), J = Array.from({ length: N + 1 }, (R, C) => a * C / N), ce = Array.from({ length: N * 4 + 1 }, (R, C) => o - C * D / (N * 4)), q = Array.from({ length: 5 }, (R, C) => 46 + C * V / 4), G = Array.from({ length: 8 }, (R, C) => 46 + (C + 0.5) * V / 8), ue = Math.max(1, Math.ceil(ie / Math.max(2, Math.floor(V / 64)))), X = p != null && re.some((R) => R.some((C) => C >= p));
    return { W: k, H: te, padL: 46, padT: 10, iw: V, ih: D, base: o, xs: de, y: m, lines: s, yTicks: J, minor: ce, cols: q, crossX: G, every: ue, vals: re, tripped: X };
  }, [e, r, j, K, p, N, y]), z = (l) => {
    let b = l.currentTarget.getBoundingClientRect(), d = l.clientX - b.left, w = 0, k = 1 / 0;
    u.xs.forEach((te, V) => {
      let D = Math.abs(te - d);
      D < k && (k = D, w = V);
    }), ae(w);
  }, f = B != null ? u.xs[B] : 0, Y = B != null && f > u.W * 0.62;
  return /* @__PURE__ */ (0, x.jsxs)("div", { className: ["eu-ac eu-lc", ee].filter(Boolean).join(" "), children: [
    (F || n) && /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-head", children: [
      /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-titles", children: [
        F && /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-title", children: [
          F,
          A && /* @__PURE__ */ (0, x.jsx)("span", { className: "eu-ac-jp", children: A })
        ] }),
        W && /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-ac-desc", children: W })
      ] }),
      n && n.length > 0 && /* @__PURE__ */ (0, x.jsx)("ul", { className: "eu-chart-status", "aria-label": "Status", children: n.map((l, b) => {
        var d;
        return /* @__PURE__ */ (0, x.jsxs)("li", { "data-tone": (d = l.tone) != null ? d : "amber", style: { "--i": b }, children: [
          /* @__PURE__ */ (0, x.jsx)("span", { children: l.label }),
          /* @__PURE__ */ (0, x.jsx)("b", { children: l.value })
        ] }, l.label);
      }) })
    ] }),
    /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-plot", ref: H, children: [
      /* @__PURE__ */ (0, x.jsxs)(
        "svg",
        {
          width: u.W,
          height: u.H,
          viewBox: `0 0 ${u.W} ${u.H}`,
          "data-bloom": !0,
          onPointerMove: z,
          onPointerLeave: () => ae(null),
          role: "img",
          "aria-label": F != null ? F : "Line chart",
          children: [
            u.yTicks.map((l, b) => /* @__PURE__ */ (0, x.jsx)("line", { className: "eu-ac-grid eu-lc-row", x1: u.padL, x2: u.W - 10, y1: u.y(l), y2: u.y(l) }, b)),
            /* @__PURE__ */ (0, x.jsx)("g", { className: "eu-lc-cols", children: u.cols.map((l) => /* @__PURE__ */ (0, x.jsx)("line", { x1: l, x2: l, y1: u.padT - 6, y2: u.base }, l)) }),
            /* @__PURE__ */ (0, x.jsx)("g", { className: "eu-lc-cross", children: u.crossX.map(
              (l) => u.yTicks.slice(1).map((b) => {
                let d = u.y(b);
                return /* @__PURE__ */ (0, x.jsx)("path", { d: `M${l - 4},${d}H${l + 4}M${l},${d - 4}V${d + 4}` }, `${l}-${b}`);
              })
            ) }),
            /* @__PURE__ */ (0, x.jsxs)("g", { className: "eu-lc-ruler", children: [
              /* @__PURE__ */ (0, x.jsx)("line", { className: "eu-lc-ruler-spine", x1: u.padL - 8, x2: u.padL - 8, y1: u.padT - 6, y2: u.base }),
              u.minor.map((l, b) => /* @__PURE__ */ (0, x.jsx)("line", { className: "eu-lc-ruler-tick", x1: u.padL - 12, x2: u.padL - 8, y1: l, y2: l }, b))
            ] }),
            u.yTicks.map((l, b) => /* @__PURE__ */ (0, x.jsx)("text", { className: "eu-ac-tick eu-lc-ylabel", x: u.padL - 14, y: u.y(l), textAnchor: "end", dominantBaseline: "central", children: v(l) }, b)),
            /* @__PURE__ */ (0, x.jsx)("line", { className: "eu-lc-floor", x1: u.padL - 8, x2: u.W - 10, y1: u.base, y2: u.base }),
            e.map(
              (l, b) => b % u.every === 0 ? /* @__PURE__ */ (0, x.jsx)("text", { className: "eu-ac-tick eu-lc-xlabel", x: u.xs[b], y: u.H - 6, textAnchor: b === 0 ? "start" : "middle", children: Z(l[t]) }, b) : null
            ),
            p != null && /* @__PURE__ */ (0, x.jsx)("line", { className: "eu-lc-limit", x1: u.padL, x2: u.W - 10, y1: u.y(p), y2: u.y(p) }),
            u.lines.map((l, b) => /* @__PURE__ */ (0, x.jsxs)("g", { className: "eu-ac-series", "data-tone": ra(r[b], b), children: [
              /* @__PURE__ */ (0, x.jsx)("path", { className: "eu-lc-line", d: Ve(l, i), pathLength: 1, style: { "--k": b } }),
              T && l.map(([d, w], k) => /* @__PURE__ */ (0, x.jsx)("circle", { className: "eu-lc-dot", cx: d, cy: w, r: 3 }, k))
            ] }, r[b].key)),
            B != null && /* @__PURE__ */ (0, x.jsxs)("g", { className: "eu-ac-cursor", children: [
              /* @__PURE__ */ (0, x.jsx)("line", { x1: f, x2: f, y1: u.padT, y2: u.base }),
              u.lines.map((l, b) => /* @__PURE__ */ (0, x.jsx)("circle", { cx: f, cy: l[B][1], r: 3.5, "data-tone": ra(r[b], b) }, b))
            ] })
          ]
        }
      ),
      /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-lc-alarm", "aria-live": "polite", children: u.tripped && E.map((l) => /* @__PURE__ */ (0, x.jsx)("span", { children: l }, l)) }),
      B != null && /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-tip", style: Y ? { right: u.W - f + 12 } : { left: f + 12 }, children: [
        /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-ac-tip-x", children: Z(e[B][t]) }),
        r.map((l, b) => /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-tip-row", "data-tone": ra(l, b), children: [
          /* @__PURE__ */ (0, x.jsx)("i", {}),
          /* @__PURE__ */ (0, x.jsx)("span", { children: l.label }),
          /* @__PURE__ */ (0, x.jsx)("b", { children: v(u.vals[B][b]) })
        ] }, l.key))
      ] })
    ] }),
    $ && /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-ac-legend", children: r.map((l, b) => /* @__PURE__ */ (0, x.jsxs)("span", { "data-tone": ra(l, b), children: [
      /* @__PURE__ */ (0, x.jsx)("i", {}),
      l.label
    ] }, l.key)) }),
    (Q || O) && /* @__PURE__ */ (0, x.jsxs)("div", { className: "eu-ac-foot", children: [
      Q && /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-ac-foot-main", children: Q }),
      O && /* @__PURE__ */ (0, x.jsx)("div", { className: "eu-ac-foot-note", children: O })
    ] })
  ] });
}

// vendor/eva-ui/src/bar-chart.tsx
var ne = require("react");
var c = require("react/jsx-runtime"), Pa = ["mint", "blue", "amber", "red"], ua = 150, nt = 150, za = 40, it = 83, ja = { phase: "rest", t: 0, tick: 0 }, st = (e, t) => {
  if (!t) return 0.5;
  let r = Math.sin(e * 12.9898 + t * 78.233) * 43758.5453;
  return r - Math.floor(r);
}, lt = ["mint", "blue", "amber", "red", "grey"], oa = (e, t) => {
  var r;
  return (r = e.tone) != null ? r : Pa[t % Pa.length];
};
function Ba({
  data: e,
  xKey: t,
  series: r,
  highlight: i = [],
  warn: p,
  alert: E,
  spike: n,
  spikeScale: N = 2.8,
  status: y,
  tags: T,
  axes: $ = !1,
  legend: K = !1,
  height: F = 240,
  title: A,
  titleJp: W,
  description: Q,
  footer: O,
  footerNote: Z,
  ranges: v,
  formatX: ee = (P) => String(P),
  formatY: H = (P) => Math.abs(P) >= 1e3 ? `${(P / 1e3).toFixed(1)}k` : String(Math.round(P)),
  className: j
}) {
  let P = (0, ne.useId)().replace(/:/g, ""), B = (0, ne.useRef)(null), [ae, u] = (0, ne.useState)(560), [z, f] = (0, ne.useState)(null), [Y, l] = (0, ne.useState)(v ? v[0].points : 0);
  (0, ne.useEffect)(() => {
    let a = B.current;
    if (!a) return;
    let m = new ResizeObserver(([s]) => u(Math.max(240, Math.round(s.contentRect.width))));
    return m.observe(a), () => m.disconnect();
  }, []);
  let b = (0, ne.useMemo)(() => Y ? e.slice(-Y) : e, [e, Y]), d = b.length, w = Math.min(26, nt / Math.max(1, d - 1)), [k, te] = (0, ne.useState)(ja);
  (0, ne.useEffect)(() => {
    let a = 0, m = 0;
    if (!n)
      return a = requestAnimationFrame(() => te(ja)), () => cancelAnimationFrame(a);
    let s = () => {
      te({ phase: "live", t: 1 / 0, tick: 0 });
      let G = 0;
      m = window.setInterval(() => te({ phase: "live", t: 1 / 0, tick: ++G }), it);
    };
    if (window.matchMedia("(prefers-reduced-motion: reduce)").matches)
      return a = requestAnimationFrame(() => te({ phase: "live", t: 1 / 0, tick: 0 })), () => cancelAnimationFrame(a);
    let J = performance.now(), ce = (d - 1) * w + ua + za, q = () => {
      let G = performance.now() - J;
      if (G >= ce) return s();
      te({ phase: "rise", t: G, tick: 0 }), a = requestAnimationFrame(q);
    };
    return a = requestAnimationFrame(q), () => {
      cancelAnimationFrame(a), window.clearInterval(m);
    };
  }, [n, d, w]);
  let V = e.length - b.length, D = (0, ne.useMemo)(() => new Set(i.map((a) => a - V)), [i, V]), o = (0, ne.useMemo)(() => {
    let a = $ ? 40 : 6, m = 6, s = 6, J = 40, ce = ae, q = F, G = ce - a - m, ue = q - s - J, X = s + ue, R = b.length, C = G / Math.max(1, R), pe = b.map((h) => r.map((g) => Number(h[g.key]) || 0)), fe = (h) => h.reduce((g, _) => g + _, 0), U = pe.map(fe), me = n !== void 0 ? Math.max(1, ...U) * Math.max(1.2, N) : De(Math.max(1, ...U) * 1.08), Le = (h) => 0.94 + h * 37 % 11 / 80, Ne = U.map((h, g) => Le(g) * me), Xe = (h) => k.phase === "live" ? 1 : k.phase === "rise" ? Math.min(1, Math.max(0, (k.t - h * w) / ua)) : 0, Ee = U.map((h, g) => !n || k.phase === "rest" ? h : k.phase === "rise" ? h + (Ne[g] - h) * Xe(g) : Ne[g] * (1 + (st(g, k.tick) - 0.5) * 0.07)), Me = pe.map(
      (h, g) => Ee[g] === U[g] ? h : h.map((_) => U[g] ? _ * Ee[g] / U[g] : Ee[g] / h.length)
    ), je = Me.map(fe), Fe = n && k.phase === "live" ? Ne : je, Ue = (h) => E != null && Fe[h] >= E ? "alert" : p != null && Fe[h] >= p ? "warn" : void 0, Ye = (h) => {
      let g = k.t - (h * w + ua);
      return !!n && k.phase === "rise" && g >= 0 && g < za;
    }, ye = (h) => X - h / me * ue, Be = (h) => a + h * C, ve = Me.map((h, g) => {
      let _ = 0;
      return h.map((le) => {
        let Je = { x: Be(g) + C * 0.16, w: C * 0.68, y: ye(_ + le), h: ye(_) - ye(_ + le) };
        return _ += le, Je;
      });
    }), L = Me.flatMap((h, g) => {
      if (D.has(g)) return [];
      let _ = 0;
      return h.map((le, Je) => {
        let Se = { i: g, k: Je, x: Be(g) - 0.3, w: C + 0.6, y: ye(_ + le), h: ye(_) - ye(_ + le) };
        return _ += le, Se;
      });
    }), I = 15, Ie = [...D].filter((h) => h >= 0 && h < R).map((h) => {
      let g = Math.max(1, Math.round(je[h] / me * (ue / I)));
      return {
        i: h,
        pills: Array.from({ length: g }, (_, le) => ({
          x: Be(h) + C * 0.06,
          w: C * 0.88,
          y: X - (le + 1) * I + 2,
          h: I - 4
        }))
      };
    }), Te = Array.from({ length: Math.floor(G / 9) }, (h, g) => ({
      x: a + 4 + g * 9,
      major: g % 6 === 0,
      skip: g % 12 === 11
    })), $e = Array.from({ length: Math.floor(G / 6) + 1 }, (h, g) => ({
      x: a + g * 6,
      major: g % 5 === 0
    })), We = Array.from({ length: Math.ceil(G / 36) + 2 }, (h, g) => a + g * 36), Ke = Array.from({ length: 5 }, (h, g) => me * g / 4), Ze = Math.max(1, Math.ceil(R / Math.max(2, Math.floor(G / 56)))), Ce = je.map((h, g) => g).filter(Ye), se = Ce.length > 0;
    return { W: ce, H: q, padL: a, padT: s, iw: G, ih: ue, base: X, band: C, x0: Be, y: ye, bars: ve, plate: L, level: Ue, impacts: Ce, ceilingHit: se, caps: Ie, topTicks: Te, axisTicks: $e, guides: We, yTicks: Ke, every: Ze, vals: Me, n: R };
  }, [b, r, ae, F, $, D, p, E, n, N, k, w]), ie = (a) => {
    let m = a.currentTarget.getBoundingClientRect(), s = Math.floor((a.clientX - m.left - o.padL) / o.band);
    f(s >= 0 && s < o.n ? s : null);
  }, de = z != null ? o.x0(z) + o.band / 2 : 0, re = z != null && de > o.W * 0.62;
  return /* @__PURE__ */ (0, c.jsxs)("div", { className: ["eu-ac eu-bc", j].filter(Boolean).join(" "), "data-spike": n ? "" : void 0, children: [
    (A || v || y) && /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-head", children: [
      /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-titles", children: [
        A && /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-title", children: [
          A,
          W && /* @__PURE__ */ (0, c.jsx)("span", { className: "eu-ac-jp", children: W })
        ] }),
        Q && /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-desc", children: Q })
      ] }),
      y && y.length > 0 && /* @__PURE__ */ (0, c.jsx)("ul", { className: "eu-chart-status", "aria-label": "Status", children: y.map((a, m) => {
        var s;
        return /* @__PURE__ */ (0, c.jsxs)("li", { "data-tone": (s = a.tone) != null ? s : "amber", style: { "--i": m }, children: [
          /* @__PURE__ */ (0, c.jsx)("span", { children: a.label }),
          /* @__PURE__ */ (0, c.jsx)("b", { children: a.value })
        ] }, a.label);
      }) }),
      v && /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-ranges", role: "group", "aria-label": "Range", children: v.map((a) => /* @__PURE__ */ (0, c.jsx)(
        "button",
        {
          type: "button",
          className: "eu-ac-range",
          "aria-pressed": Y === a.points,
          onClick: () => l(a.points),
          children: a.label
        },
        a.label
      )) })
    ] }),
    /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-plot", ref: B, children: [
      /* @__PURE__ */ (0, c.jsxs)(
        "svg",
        {
          width: o.W,
          height: o.H,
          viewBox: `0 0 ${o.W} ${o.H}`,
          "data-bloom": !0,
          onPointerMove: ie,
          onPointerLeave: () => f(null),
          role: "img",
          "aria-label": A != null ? A : "Bar chart",
          children: [
            /* @__PURE__ */ (0, c.jsxs)("defs", { children: [
              /* @__PURE__ */ (0, c.jsx)("clipPath", { id: `${P}-clip`, children: /* @__PURE__ */ (0, c.jsx)("rect", { x: o.padL, y: 0, width: o.iw, height: o.base }) }),
              lt.map((a) => /* @__PURE__ */ (0, c.jsxs)("linearGradient", { id: `${P}-${a}`, x1: "0", y1: "0", x2: "0", y2: "1", children: [
                /* @__PURE__ */ (0, c.jsx)("stop", { offset: "0", className: "eu-bc-stop-top", "data-tone": a }),
                /* @__PURE__ */ (0, c.jsx)("stop", { offset: "1", className: "eu-bc-stop-low", "data-tone": a })
              ] }, a))
            ] }),
            o.yTicks.map((a, m) => /* @__PURE__ */ (0, c.jsx)("line", { className: "eu-ac-grid", x1: o.padL, x2: o.W - 6, y1: o.y(a), y2: o.y(a) }, m)),
            $ && o.yTicks.map((a, m) => /* @__PURE__ */ (0, c.jsx)("text", { className: "eu-ac-tick", x: o.padL - 8, y: o.y(a), textAnchor: "end", dominantBaseline: "central", children: H(a) }, m)),
            z != null && /* @__PURE__ */ (0, c.jsx)("rect", { className: "eu-bc-hover", x: o.x0(z), y: o.padT, width: o.band, height: o.ih }),
            /* @__PURE__ */ (0, c.jsxs)("g", { className: "eu-bc-bars", children: [
              o.bars.map(
                (a, m) => a.map((s, J) => /* @__PURE__ */ (0, c.jsx)(
                  "rect",
                  {
                    className: "eu-bc-bar",
                    "data-tone": D.has(m) ? "amber" : oa(r[J], J),
                    "data-level": o.level(m),
                    "data-top": J === a.length - 1 ? "" : void 0,
                    x: s.x,
                    width: s.w,
                    rx: J === a.length - 1 ? 4 : 0,
                    style: { y: s.y, height: Math.max(0, s.h), "--i": m }
                  },
                  `${m}-${J}`
                ))
              ),
              o.impacts.map((a) => /* @__PURE__ */ (0, c.jsx)("rect", { className: "eu-bc-impact", x: o.bars[a][0].x, width: o.bars[a][0].w, y: 0, height: o.padT + o.ih * 0.08 }, `hit-${a}`))
            ] }),
            /* @__PURE__ */ (0, c.jsx)("g", { className: "eu-bc-plate", clipPath: `url(#${P}-clip)`, children: /* @__PURE__ */ (0, c.jsxs)("g", { children: [
              /* @__PURE__ */ (0, c.jsx)("g", { className: "eu-bc-guides", children: o.guides.map((a) => /* @__PURE__ */ (0, c.jsx)("line", { x1: a, x2: a, y1: o.padT + 16, y2: o.base }, a)) }),
              /* @__PURE__ */ (0, c.jsx)("g", { className: "eu-bc-ruler", children: o.topTicks.map(
                (a) => a.skip ? null : /* @__PURE__ */ (0, c.jsx)("line", { "data-major": a.major ? "" : void 0, x1: a.x, x2: a.x, y1: o.padT, y2: o.padT + (a.major ? 11 : 8) }, a.x)
              ) }),
              /* @__PURE__ */ (0, c.jsx)("g", { className: "eu-bc-rise", children: o.plate.map((a) => {
                let m = o.level(a.i), s = m === "alert" ? "red" : m === "warn" ? "amber" : oa(r[a.k], a.k);
                return /* @__PURE__ */ (0, c.jsx)(
                  "rect",
                  {
                    className: "eu-bc-step",
                    "data-level": m,
                    x: a.x,
                    width: a.w,
                    fill: `url(#${P}-${s})`,
                    style: { y: a.y, height: Math.max(0, a.h), "--i": a.i }
                  },
                  `${a.i}-${a.k}`
                );
              }) }),
              o.impacts.map((a) => /* @__PURE__ */ (0, c.jsx)("rect", { className: "eu-bc-impact", x: o.x0(a) - 0.3, width: o.band + 0.6, y: 0, height: o.padT + o.ih * 0.08 }, `hit-${a}`)),
              /* @__PURE__ */ (0, c.jsx)("g", { className: "eu-bc-caps", children: o.caps.map(
                (a) => a.pills.map((m, s) => /* @__PURE__ */ (0, c.jsx)(
                  "rect",
                  {
                    className: "eu-bc-cap",
                    x: m.x,
                    y: m.y,
                    width: m.w,
                    height: m.h,
                    rx: m.h / 2,
                    style: { "--j": s }
                  },
                  `${a.i}-${s}`
                ))
              ) })
            ] }) }),
            n !== void 0 && /* @__PURE__ */ (0, c.jsx)(
              "line",
              {
                className: "eu-bc-ceiling",
                "data-hit": o.ceilingHit ? "" : void 0,
                x1: o.padL,
                x2: o.padL + o.iw,
                y1: o.padT,
                y2: o.padT
              }
            ),
            /* @__PURE__ */ (0, c.jsxs)("g", { className: "eu-bc-axis", children: [
              /* @__PURE__ */ (0, c.jsx)("line", { className: "eu-bc-axis-line", x1: o.padL, x2: o.padL + o.iw, y1: o.base + 1, y2: o.base + 1 }),
              /* @__PURE__ */ (0, c.jsx)("line", { className: "eu-bc-axis-line2", x1: o.padL, x2: o.padL + o.iw, y1: o.base + 12, y2: o.base + 12 }),
              o.axisTicks.map((a) => /* @__PURE__ */ (0, c.jsx)(
                "line",
                {
                  className: "eu-bc-axis-tick",
                  "data-major": a.major ? "" : void 0,
                  x1: a.x,
                  x2: a.x,
                  y1: o.base + (a.major ? 2 : 5),
                  y2: o.base + (a.major ? 12 : 9)
                },
                a.x
              ))
            ] }),
            b.map(
              (a, m) => m % o.every === 0 ? /* @__PURE__ */ (0, c.jsx)("text", { className: "eu-ac-tick eu-bc-xlabel", x: o.x0(m) + o.band / 2, y: o.H - 8, textAnchor: "middle", children: ee(a[t]) }, m) : null
            )
          ]
        },
        Y
      ),
      z != null && /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-tip", style: re ? { right: o.W - de + 12 } : { left: de + 12 }, children: [
        /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-tip-x", children: ee(b[z][t]) }),
        r.map((a, m) => /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-tip-row", "data-tone": oa(a, m), children: [
          /* @__PURE__ */ (0, c.jsx)("i", {}),
          /* @__PURE__ */ (0, c.jsx)("span", { children: a.label }),
          /* @__PURE__ */ (0, c.jsx)("b", { children: H(o.vals[z][m]) })
        ] }, a.key))
      ] })
    ] }),
    T && T.length > 0 && /* @__PURE__ */ (0, c.jsx)("ul", { className: "eu-chart-tags", children: T.map((a) => /* @__PURE__ */ (0, c.jsx)("li", { children: a }, a)) }),
    K && /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-legend", children: r.map((a, m) => /* @__PURE__ */ (0, c.jsxs)("span", { "data-tone": oa(a, m), children: [
      /* @__PURE__ */ (0, c.jsx)("i", {}),
      a.label
    ] }, a.key)) }),
    (O || Z) && /* @__PURE__ */ (0, c.jsxs)("div", { className: "eu-ac-foot", children: [
      O && /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-foot-main", children: O }),
      Z && /* @__PURE__ */ (0, c.jsx)("div", { className: "eu-ac-foot-note", children: Z })
    ] })
  ] });
}

// vendor/eva-ui/src/progress.ts
var Ia = (...e) => e.filter(Boolean).join(" ");

// vendor/eva-ui/src/level-bars.tsx
var be = require("react/jsx-runtime"), da = (e) => Math.min(1, Math.max(0, e)), ca = (e) => typeof e == "string" || typeof e == "number" ? String(e) : void 0;
function $a({
  columns: e,
  segments: t = 8,
  max: r = 100,
  threshold: i,
  thresholdLine: p = !0,
  thresholdLabel: E,
  label: n,
  labels: N = !0,
  box: y = !1,
  className: T,
  style: $,
  "aria-label": K
}) {
  var Z;
  let F = Math.max(1, Math.round(t)), A = i === void 0 ? void 0 : da(i / (r || 1)), W = n != null && n !== !1, Q = E != null && E !== !1, O = N && e.some((v) => v.label !== void 0 && v.label !== null);
  return /* @__PURE__ */ (0, be.jsxs)(
    "div",
    {
      role: "group",
      "aria-label": (Z = ca(n)) != null ? Z : K,
      className: Ia("eu-mtr eu-mtr-lb", y && "eu-life-box eu-mtr-box", T),
      style: $,
      children: [
        W || Q ? /* @__PURE__ */ (0, be.jsxs)("div", { className: "eu-life-head", "aria-hidden": ca(n) ? !0 : void 0, children: [
          /* @__PURE__ */ (0, be.jsx)("span", { children: W ? n : null }),
          Q ? /* @__PURE__ */ (0, be.jsx)("span", { className: "eu-txt-alert", children: E }) : null
        ] }) : null,
        /* @__PURE__ */ (0, be.jsxs)("div", { className: "eu-mtr-lb-plot", children: [
          A !== void 0 && p ? /* @__PURE__ */ (0, be.jsx)("div", { className: "eu-safety-line", style: { bottom: `${(A * 100).toFixed(3)}%` }, "aria-hidden": !0 }) : null,
          e.map((v) => {
            var z, f;
            let ee = (z = v.max) != null ? z : r, H = da(v.value / (ee || 1)), j = v.value <= 0 ? 0 : Math.max(1, Math.round(H * F)), P = A !== void 0 && H < A, B = v.tone === "red" || v.tone === void 0 && P, ae = v.tone === "amber" || v.tone === "grey" ? v.tone : void 0, u = `${Math.round(H * 100)}%`;
            return /* @__PURE__ */ (0, be.jsx)(
              "div",
              {
                role: "meter",
                "aria-label": (f = ca(v.label)) != null ? f : v.key,
                "aria-valuemin": 0,
                "aria-valuemax": ee,
                "aria-valuenow": Math.min(ee, Math.max(0, v.value)),
                "aria-valuetext": P ? `${u}, below threshold` : u,
                className: "eu-life-segs",
                "data-tone": ae,
                children: Array.from({ length: F }, (Y, l) => /* @__PURE__ */ (0, be.jsx)(
                  "span",
                  {
                    className: "eu-life-seg",
                    "data-lit": F - l <= j ? "true" : "false",
                    "data-bad": B ? "true" : "false",
                    "data-tone": ae
                  },
                  l
                ))
              },
              v.key
            );
          })
        ] }),
        O ? /* @__PURE__ */ (0, be.jsx)("div", { className: "eu-mtr-lb-labels", "aria-hidden": !0, children: e.map((v) => {
          var P;
          let ee = da(v.value / (((P = v.max) != null ? P : r) || 1)), H = v.tone === "red" || v.tone === void 0 && A !== void 0 && ee < A, j = v.tone === "amber" || v.tone === "grey" ? v.tone : void 0;
          return /* @__PURE__ */ (0, be.jsx)("span", { className: "eu-life-lbl", "data-bad": H ? "true" : "false", "data-tone": j, children: v.label }, v.key);
        }) }) : null
      ]
    }
  );
}
