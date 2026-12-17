/*! Parts of Evangelion UI, MIT: see vendor/eva-ui/LICENSE */
var he = Object.defineProperty, ga = Object.defineProperties, ma = Object.getOwnPropertyDescriptor, ha = Object.getOwnPropertyDescriptors, ba = Object.getOwnPropertyNames, me = Object.getOwnPropertySymbols;
var Me = Object.prototype.hasOwnProperty, Ye = Object.prototype.propertyIsEnumerable;
var $e = (e, a, t) => a in e ? he(e, a, { enumerable: !0, configurable: !0, writable: !0, value: t }) : e[a] = t, C = (e, a) => {
  for (var t in a || (a = {}))
    Me.call(a, t) && $e(e, t, a[t]);
  if (me)
    for (var t of me(a))
      Ye.call(a, t) && $e(e, t, a[t]);
  return e;
}, be = (e, a) => ga(e, ha(a));
var ve = (e, a) => {
  var t = {};
  for (var r in e)
    Me.call(e, r) && a.indexOf(r) < 0 && (t[r] = e[r]);
  if (e != null && me)
    for (var r of me(e))
      a.indexOf(r) < 0 && Ye.call(e, r) && (t[r] = e[r]);
  return t;
};
var va = (e, a) => {
  for (var t in a)
    he(e, t, { get: a[t], enumerable: !0 });
}, xa = (e, a, t, r) => {
  if (a && typeof a == "object" || typeof a == "function")
    for (let l of ba(a))
      !Me.call(e, l) && l !== t && he(e, l, { get: () => a[l], enumerable: !(r = ma(a, l)) || r.enumerable });
  return e;
};
var ya = (e) => xa(he({}, "__esModule", { value: !0 }), e);

// vendor/eva-ui/src/index.ts
var ja = {};
va(ja, {
  EvaAlertFlash: () => la,
  EvaShell: () => aa,
  EvaStatTile: () => da,
  EvaStatusPlate: () => ua,
  EvaWaveform: () => na
});
module.exports = ya(ja);

// vendor/eva-ui/src/theme.tsx
var v = require("react"), ea = require("react/jsx-runtime");
var Re = {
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
}, Ke = (0, v.createContext)("original"), Ze = Ke.Provider, Qe = () => (0, v.useContext)(Ke);
var wa = (0, v.createContext)(null);
function Je({
  enabled: e,
  defaultEnabled: a = !0,
  onEnabledChange: t,
  children: r
}) {
  let [l, f] = (0, v.useState)(a), p = e != null ? e : l, u = (0, v.useCallback)(
    (y) => {
      e === void 0 && f(y), t == null || t(y);
    },
    [e, t]
  ), s = (0, v.useCallback)(() => {
    u(!p);
  }, [p, u]), c = (0, v.useMemo)(
    () => ({ enabled: p, setEnabled: u, toggle: s }),
    [p, u, s]
  );
  return /* @__PURE__ */ (0, ea.jsx)(wa.Provider, { value: c, children: r });
}

// vendor/eva-ui/src/shell.tsx
var ie = require("react/jsx-runtime");
function aa({
  theme: e = "original",
  postProcessing: a = !0,
  className: t,
  children: r
}) {
  return /* @__PURE__ */ (0, ie.jsx)("div", { className: `eva-root ${""}`, children: /* @__PURE__ */ (0, ie.jsx)(
    "div",
    {
      className: t ? `eu-shell ${t}` : "eu-shell",
      "data-theme": e === "original" ? "amber" : e,
      "data-fui": e === "original" ? void 0 : "",
      "data-halation": !a || e === "mono" ? "off" : "on",
      children: /* @__PURE__ */ (0, ie.jsx)(Ze, { value: e, children: /* @__PURE__ */ (0, ie.jsx)(Je, { enabled: a, children: r }) })
    }
  ) });
}

// vendor/eva-ui/src/waveform.tsx
var T = require("react");

// vendor/eva-ui/src/post-sync.ts
var ta = /* @__PURE__ */ new Map(), Ce = /* @__PURE__ */ new Set(), Ea = /* @__PURE__ */ new Set(), Na = /* @__PURE__ */ new Set();
function ra(e, a) {
  return ta.set(e, a), Ce.add(e), Ea.forEach((t) => t()), () => {
    ta.delete(e), Ce.delete(e);
  };
}
function oa(e) {
  Ce.add(e), Na.forEach((a) => a());
}

// vendor/eva-ui/src/waveform.tsx
var g = require("react/jsx-runtime"), ia = (e) => e === void 0 ? [] : typeof e == "string" ? [e, e] : e, Ta = (e) => e === void 0 ? [] : typeof e == "string" ? [e, e, e] : e;
function Sa(e) {
  if (!e) return {};
  let a = {
    "--wf-bg": e.background,
    "--wf-grid": e.grid,
    "--wf-back": e.carrier,
    "--wf-rail": e.rail,
    "--wf-scale": e.scale
  }, [t, r, l] = Ta(e.signal), [f, p] = ia(e.offset), [u, s] = ia(e.reference);
  return Object.assign(a, {
    "--wf-main-1": t,
    "--wf-main-2": r,
    "--wf-main-3": l,
    "--wf-offset": f,
    "--wf-offset-alert": p,
    "--wf-ref-1": u,
    "--wf-ref-2": s
  }), Object.fromEntries(Object.entries(a).filter((c) => !!c[1]));
}
function Ma(e, a) {
  let t = getComputedStyle(e), r = (f, p) => t.getPropertyValue(f).trim() || p, l = t.getPropertyValue("--eva-wide").trim() || "sans-serif";
  return {
    crossWidth: a.crossWidth,
    strand: a.strand,
    railHeight: a.railHeight,
    bg: r("--wf-bg", a.bg),
    cross: r("--wf-grid", a.cross),
    back: r("--wf-back", a.back),
    signal: [r("--wf-main-1", a.main[0]), r("--wf-main-2", a.main[1]), r("--wf-main-3", a.main[2])],
    ref: [r("--wf-ref-1", a.dummy[0]), r("--wf-ref-2", a.dummy[1])],
    offset: [r("--wf-offset", a.trim[0]), r("--wf-offset-alert", a.trim[1])],
    rail: r("--wf-rail", a.rail),
    scale: r("--wf-scale", a.scale),
    font: r("--wf-font", a.font).replace("{wide}", l)
  };
}
var Ae = (e) => e > 0 ? `+${e}` : `${e}`;
function Ra(e, a, t) {
  switch (e) {
    case "offset":
      return t ? `var(--wf-offset-alert, ${a.trim[1]})` : `var(--wf-offset, ${a.trim[0]})`;
    case "carrier":
      return `var(--wf-back, ${a.back})`;
    case "reference":
      return `var(--wf-ref-1, ${a.dummy[0]})`;
    default:
      return `var(--wf-main-2, ${a.main[1]})`;
  }
}
function na({
  phase: e = 12,
  tolerance: a = 22,
  reference: t = !1,
  amplitude: r = 0.36,
  speed: l = 1,
  cycles: f = 1.25,
  paused: p = !1,
  axis: u = !0,
  ticks: s,
  grid: c = !0,
  rails: y = !0,
  title: A,
  subtitle: B,
  readout: w,
  legend: F,
  header: se = !0,
  colors: z,
  height: G,
  ariaLabel: Y,
  className: xe,
  style: ye
}) {
  var Le, je, Pe, Ie, qe;
  let V = (0, T.useRef)(null), U = (0, T.useRef)(null), P = (0, T.useRef)(null), X = Qe(), we = Re[X], S = {
    phase: e,
    tolerance: a,
    reference: t,
    amplitude: r,
    speed: l,
    cycles: f,
    paused: p,
    axis: u,
    grid: c,
    rails: y,
    tickMin: (Le = s == null ? void 0 : s.min) != null ? Le : -5,
    tickMax: (je = s == null ? void 0 : s.max) != null ? je : 5,
    tickStep: (Pe = s == null ? void 0 : s.step) != null ? Pe : 1,
    tickFormat: (Ie = s == null ? void 0 : s.format) != null ? Ie : Ae,
    theme: X,
    colorKey: JSON.stringify(z != null ? z : null)
  }, m = (0, T.useRef)(S), L = (0, T.useRef)(() => {
  });
  (0, T.useEffect)(() => {
    m.current = S;
  }), (0, T.useEffect)(() => {
    let D = V.current, I = U.current, M = P.current;
    if (!D || !I || !M) return;
    let o = M.getContext("2d");
    if (!o) return;
    let Ee = window.matchMedia("(prefers-reduced-motion: reduce)"), We = Ee.matches, k = 600, K = 240, Z = 1, Ne = null, He = 0, Oe = () => {
      Ne = Ma(D, Re[m.current.theme]), He = performance.now();
    }, Q = !0, J = !document.hidden, j = 0, ee = 0, de = 0, ue = (R) => {
      let n = m.current;
      (!Ne || performance.now() - He > 1e3) && Oe();
      let d = Ne;
      o.save(), o.setTransform(Z, 0, 0, Z, 0, 0), o.clearRect(0, 0, k, K), d.bg !== "transparent" && (o.fillStyle = d.bg, o.fillRect(0, 0, k, K));
      let fe = n.rails ? 24 : 12, q = K - (n.axis ? 30 : n.rails ? 14 : 12), pe = (fe + q) * 0.5, Se = (q - fe) * Math.max(0, Math.min(0.5, n.amplitude)), De = n.reference ? 0 : n.phase / 50 * 1.15, _e = Math.PI * 2 * n.cycles;
      if (n.grid) {
        o.strokeStyle = d.cross, o.lineWidth = d.crossWidth;
        for (let h = 1; h <= 4; h++) {
          let E = k * h / 5;
          for (let N of [fe + 20, pe, q - 20])
            o.beginPath(), o.moveTo(E - 6, N), o.lineTo(E + 6, N), o.moveTo(E, N - 6), o.lineTo(E, N + 6), o.stroke();
        }
      }
      let ge = (h, E, N, _, te) => {
        for (let W = 0; W < _; W++) {
          let re = W / Math.max(1, _ - 1);
          o.beginPath();
          for (let H = 0; H <= 96; H++) {
            let $ = H / 96, oe = pe + Math.sin($ * _e - R * 1.55 + h + re * 1.25) * Se;
            H === 0 ? o.moveTo($ * k, oe) : o.lineTo($ * k, oe);
          }
          o.strokeStyle = E(re), o.lineWidth = N * d.strand, o.stroke();
        }
        if (te > 0) {
          o.lineWidth = 1;
          for (let W = 0; W <= 96; W += te) {
            let re = W / 96, H = re * _e - R * 1.55 + h, $ = pe + Math.sin(H) * Se, oe = pe + Math.sin(H + 1.25) * Se;
            o.strokeStyle = E(0.5), o.beginPath(), o.ellipse(re * k, ($ + oe) * 0.5, 6, Math.max(3, Math.abs(oe - $) * 0.5), 0, 0, Math.PI * 2), o.stroke();
          }
        }
      };
      if (ge(1.9 + De * 0.7, () => d.back, 1.6, 5, 0), n.reference ? ge(0, (h) => h < 0.5 ? d.ref[0] : d.ref[1], 1.5, 10, 6) : (ge(0, (h) => h < 0.35 ? d.signal[0] : h < 0.7 ? d.signal[1] : d.signal[2], 1.5, 11, 5), ge(De + 0.35, () => Math.abs(n.phase) > n.tolerance ? d.offset[1] : d.offset[0], 1.3, 6, 0)), n.rails && (o.fillStyle = d.rail, o.fillRect(0, fe - 2, k, d.railHeight), o.fillRect(0, q - 1, k, d.railHeight)), n.axis && n.tickStep > 0 && n.tickMax > n.tickMin) {
        o.fillStyle = d.scale, o.strokeStyle = d.scale, o.font = d.font, o.textAlign = "center", o.textBaseline = "top";
        let h = Math.min(200, Math.floor((n.tickMax - n.tickMin) / n.tickStep + 1e-9));
        for (let E = 0; E <= h; E++) {
          let N = +(n.tickMin + E * n.tickStep).toFixed(6), _ = k * (0.06 + (N - n.tickMin) / (n.tickMax - n.tickMin) * 0.88), te = N === 0;
          o.lineWidth = te ? 2 : 1.2, o.beginPath(), o.moveTo(_, q + 2), o.lineTo(_, q + (te ? 10 : 6)), o.stroke(), o.fillText(n.tickFormat(N), _, q + 11);
        }
      }
      o.restore(), oa(M);
    }, Te = () => !We && !m.current.paused && m.current.speed !== 0, Be = (R) => {
      if (j = 0, !Q || !J) return;
      let n = de === 0 ? 0.016 : Math.min(0.08, (R - de) / 1e3);
      de = R, Te() && (ee += n * m.current.speed), ue(ee), Te() && (j = requestAnimationFrame(Be));
    }, ae = () => {
      !Q || !J || (de = 0, Te() ? j || (j = requestAnimationFrame(Be)) : ue(ee));
    }, ce = () => {
      j && (cancelAnimationFrame(j), j = 0);
    }, Fe = () => {
      k = Math.max(80, I.clientWidth), K = Math.max(60, I.clientHeight), Z = Math.min(window.devicePixelRatio || 1, 2), M.width = Math.round(k * Z), M.height = Math.round(K * Z), Q && J && ue(ee);
    };
    Fe();
    let Ge = new ResizeObserver(Fe);
    Ge.observe(I), L.current = () => {
      Oe(), j || ae();
    };
    let Ve = (R) => {
      We = R.matches, ce(), ae();
    };
    Ee.addEventListener("change", Ve);
    let Ue = new IntersectionObserver(
      (R) => {
        var n, d;
        Q = (d = (n = R[0]) == null ? void 0 : n.isIntersecting) != null ? d : !0, Q ? ae() : ce();
      },
      { threshold: 0.02 }
    );
    Ue.observe(I);
    let Xe = () => {
      J = !document.hidden, J ? ae() : ce();
    };
    document.addEventListener("visibilitychange", Xe);
    let pa = ra(M, () => ue(ee));
    return ae(), () => {
      ce(), pa(), L.current = () => {
      }, Ue.disconnect(), Ge.disconnect(), document.removeEventListener("visibilitychange", Xe), Ee.removeEventListener("change", Ve);
    };
  }, []), (0, T.useEffect)(() => {
    L.current();
  }, [e, a, t, r, l, f, p, u, c, y, S.tickMin, S.tickMax, S.tickStep, X, S.colorKey]);
  let b = w === !0 ? { label: "PHASE", value: Ae(e) } : w ? { label: w.label, value: (qe = w.value) != null ? qe : Ae(e), unit: w.unit } : null, le = se && (A != null || B != null || b != null), ke = F === !0 ? t ? [{ label: "REFERENCE", tone: "reference" }, { label: "CARRIER", tone: "carrier" }] : [{ label: "SIGNAL", tone: "signal" }, { label: "OFFSET", tone: "offset" }, { label: "CARRIER", tone: "carrier" }] : Array.isArray(F) ? F : [], ca = le || ke.length > 0, ze = !t && Math.abs(e) > a, fa = Y != null ? Y : typeof A == "string" ? `${A}: live waveform` : "Live dual-phase waveform";
  return /* @__PURE__ */ (0, g.jsxs)(
    "div",
    {
      ref: V,
      className: ["eu-wf", xe].filter(Boolean).join(" "),
      "data-chrome": ca || void 0,
      "data-alert": ze || void 0,
      style: C(C({}, Sa(z)), ye),
      children: [
        le && /* @__PURE__ */ (0, g.jsxs)("div", { className: "eu-wf-head", children: [
          (A != null || B != null) && /* @__PURE__ */ (0, g.jsxs)("div", { className: "eu-wf-titles", children: [
            A != null && /* @__PURE__ */ (0, g.jsx)("div", { className: "eu-wf-title", children: A }),
            B != null && /* @__PURE__ */ (0, g.jsx)("div", { className: "eu-wf-sub", children: B })
          ] }),
          b && /* @__PURE__ */ (0, g.jsxs)("div", { className: "eu-wf-readout", "aria-live": "polite", children: [
            b.label != null && /* @__PURE__ */ (0, g.jsx)("span", { className: "eu-wf-readout-lbl", children: b.label }),
            /* @__PURE__ */ (0, g.jsxs)("span", { className: "eu-wf-readout-val", children: [
              b.value,
              b.unit != null && /* @__PURE__ */ (0, g.jsx)("small", { children: b.unit })
            ] })
          ] })
        ] }),
        /* @__PURE__ */ (0, g.jsx)("div", { ref: U, className: "eu-wf-plot", style: G != null ? { height: G, flex: "none" } : void 0, children: /* @__PURE__ */ (0, g.jsx)("canvas", { ref: P, className: "eu-wf-canvas", "data-bloom": !0, role: "img", "aria-label": fa }) }),
        ke.length > 0 && /* @__PURE__ */ (0, g.jsx)("div", { className: "eu-wf-legend", children: ke.map((D, I) => {
          var M, o;
          return /* @__PURE__ */ (0, g.jsxs)("span", { children: [
            /* @__PURE__ */ (0, g.jsx)("i", { style: { background: (o = D.color) != null ? o : Ra((M = D.tone) != null ? M : "signal", we, ze) }, "aria-hidden": !0 }),
            D.label
          ] }, I);
        }) })
      ]
    }
  );
}

// vendor/eva-ui/src/alert-flash.tsx
var ne = require("react"), sa = require("react-dom");
var i = require("react/jsx-runtime"), Ca = {
  emergency: { word: "EMERGENCY", jp: "\u975E\u5E38\u4E8B\u614B", tag: "EMERGENCY", speed: 0.55, rate: 2 },
  danger: { word: "DANGER", jp: "\u5371\u967A", tag: "ALERT", speed: 0.18, rate: 2 },
  alert: { word: "ALERT", jp: "\u8B66\u5831", tag: "CAUTION", speed: 0.3, rate: 1 }
}, Aa = 3, za = () => () => {
};
function la({
  variant: e = "emergency",
  open: a = !0,
  word: t,
  jp: r,
  tag: l,
  speed: f,
  align: p = "marquee",
  rate: u,
  duration: s,
  onDone: c,
  contained: y = !1,
  className: A,
  style: B
}) {
  var S;
  let w = Ca[e], F = t != null ? t : w.word, se = r != null ? r : w.jp, z = l != null ? l : w.tag, G = Math.max(0, f != null ? f : w.speed), Y = Math.min(Aa, Math.max(0.2, u != null ? u : w.rate)), xe = (0, ne.useSyncExternalStore)(za, () => !0, () => !1);
  if ((0, ne.useEffect)(() => {
    if (!a || !s) return;
    let m = window.setTimeout(() => c == null ? void 0 : c(), s);
    return () => window.clearTimeout(m);
  }, [a, s, c]), (0, ne.useEffect)(() => {
    if (!a || y) return;
    let m = document.documentElement, L = m.style.overflow;
    m.style.overflow = "hidden";
    let b = (le) => {
      le.key === "Escape" && (c == null || c());
    };
    return window.addEventListener("keydown", b), () => {
      m.style.overflow = L, window.removeEventListener("keydown", b);
    };
  }, [a, y, c]), !a) return null;
  let ye = C({
    "--af-blink": `${(1 / Y).toFixed(3)}s`,
    "--af-scroll": G > 0 ? `${(1 / G).toFixed(3)}s` : "0s"
  }, B), V = p === "center", U = Array.from({ length: V ? 1 : 6 }, (m, L) => /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-word", "data-bloom": "text", children: F }, L)), P = (m) => Array.from({ length: m }, (L, b) => /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-plate", "data-bloom": "text", children: se }, b)), X = /* @__PURE__ */ (0, i.jsxs)(
    "div",
    {
      className: ["eu-af", A].filter(Boolean).join(" "),
      "data-variant": e,
      "data-contained": y ? "" : void 0,
      "data-bloom-cover": y ? void 0 : "",
      "data-still": G === 0 || V ? "" : void 0,
      "data-align": V ? "center" : void 0,
      role: "alert",
      "aria-label": `${F} ${se}`,
      style: ye,
      children: [
        e === "emergency" && /* @__PURE__ */ (0, i.jsxs)(i.Fragment, { children: [
          /* @__PURE__ */ (0, i.jsxs)("div", { className: "eu-af-row eu-af-row-top", children: [
            /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-chev eu-af-blinker", "data-dir": "up" }),
            /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-plates eu-af-drift-r", children: P(8) })
          ] }),
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-band", "data-bloom": !0, children: /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-track", children: U }) }),
          /* @__PURE__ */ (0, i.jsxs)("div", { className: "eu-af-row eu-af-row-bot", children: [
            /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-chev eu-af-blinker", "data-dir": "down" }),
            /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-plates eu-af-drift-r", children: P(8) })
          ] })
        ] }),
        e === "danger" && /* @__PURE__ */ (0, i.jsxs)(i.Fragment, { children: [
          /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-tag eu-af-blinker", "data-corner": "tl", children: z }),
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-plates eu-af-plates-solo", children: P(1) }),
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-band", "data-bloom": !0, children: /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-blinker", children: /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-track", children: U }) }) }),
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-plates eu-af-plates-solo", children: P(1) }),
          /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-tag eu-af-blinker", "data-corner": "br", children: z })
        ] }),
        e === "alert" && /* @__PURE__ */ (0, i.jsxs)(i.Fragment, { children: [
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-tape", "data-dir": "in", "data-bloom": !0, children: /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-diamond", "data-bloom": !0 }) }),
          /* @__PURE__ */ (0, i.jsxs)("div", { className: "eu-af-band", "data-bloom": !0, children: [
            /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-fader", children: /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-track", children: U }) }),
            /* @__PURE__ */ (0, i.jsxs)("div", { className: "eu-af-caution", "aria-hidden": !0, children: [
              /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-caution-bar", "data-bloom": !0 }),
              /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-caution-tag", "data-bloom": "text", children: z })
            ] })
          ] }),
          /* @__PURE__ */ (0, i.jsx)("div", { className: "eu-af-tape", "data-dir": "in", "data-bloom": !0, children: /* @__PURE__ */ (0, i.jsx)("span", { className: "eu-af-diamond", "data-bloom": !0 }) })
        ] })
      ]
    }
  );
  if (y) return X;
  if (!xe) return null;
  let we = (S = document.querySelector(".eu-shell")) != null ? S : document.body;
  return (0, sa.createPortal)(X, we);
}

// vendor/eva-ui/src/sync/stat-tile.tsx
var x = require("react/jsx-runtime");
function da(s) {
  var c = s, { label: e, labelJp: a, value: t, unit: r, caption: l, tone: f = "default", className: p } = c, u = ve(c, ["label", "labelJp", "value", "unit", "caption", "tone", "className"]);
  return /* @__PURE__ */ (0, x.jsxs)("div", be(C({}, u), { className: ["eu-sync-ro", "eu-sync-part", p].filter(Boolean).join(" "), "data-tone": f, children: [
    e != null || a != null ? /* @__PURE__ */ (0, x.jsxs)("span", { className: "eu-sync-ro-k", children: [
      e,
      a != null ? /* @__PURE__ */ (0, x.jsxs)(x.Fragment, { children: [
        e != null ? " " : null,
        /* @__PURE__ */ (0, x.jsx)("i", { children: a })
      ] }) : null
    ] }) : null,
    t != null || r != null ? /* @__PURE__ */ (0, x.jsxs)("span", { className: "eu-sync-ro-v", "data-bloom": "text", children: [
      t != null ? /* @__PURE__ */ (0, x.jsx)("b", { children: t }) : null,
      r != null ? /* @__PURE__ */ (0, x.jsx)("small", { children: r }) : null
    ] }) : null,
    l != null ? /* @__PURE__ */ (0, x.jsx)("span", { className: "eu-sync-ro-sub", children: l }) : null
  ] }));
}

// vendor/eva-ui/src/sync/status-plate.tsx
var O = require("react/jsx-runtime"), La = {
  neutral: "STANDBY",
  ok: "NOMINAL",
  warn: "WARNING",
  alert: "ALERT"
};
function ua(p) {
  var u = p, { tone: e = "neutral", label: a, labelJp: t, live: r = !0, className: l } = u, f = ve(u, ["tone", "label", "labelJp", "live", "className"]);
  let s = a === void 0 ? La[e] : a;
  return /* @__PURE__ */ (0, O.jsxs)(
    "div",
    be(C({
      role: r ? "status" : void 0,
      "aria-live": r ? "polite" : void 0
    }, f), {
      className: ["eu-sync-plate", "eu-sync-part", l].filter(Boolean).join(" "),
      "data-tone": e,
      children: [
        s,
        t != null ? /* @__PURE__ */ (0, O.jsxs)(O.Fragment, { children: [
          s != null ? " " : null,
          /* @__PURE__ */ (0, O.jsx)("i", { children: t })
        ] }) : null
      ]
    })
  );
}
