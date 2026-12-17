# EVA-UI, the parts we use

A few components from [Evangelion UI](https://www.ff.bio/ui/evangelion)
(MIT, see LICENSE), copied in as its registry hands them out
(`https://www.ff.bio/r/eva-<name>.json`), for the Lab and Monitor's EVA look.

- `src/`: the copied files. Only `fonts.ts` is changed (no next/font), and
  `index.ts` is ours.
- `dist/eva-ui.js`, `../../resources/public/ui/eva/eva-ui.css`: built from
  `src/` with esbuild, and checked in, so the app's build needs no esbuild.
  shadow-cljs reads the JS as the package `eva-ui` (see `shadow-cljs.edn`).

Rebuild after changing `src/`, from the repository root:

    sh vendor/eva-ui/build.sh
