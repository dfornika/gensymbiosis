// Only what level-bars.tsx needs from EVA-UI's progress.tsx (whose gauge
// needs a UI kit gensymbiosis doesn't carry). The meter styles come with it.
import "./styles/evangelion-meter.css";

/** The colour a gauge draws in. Each theme maps it (Mono to greys only). */
export type EvaGaugeTone = "mint" | "amber" | "red" | "grey";

export const cx = (...parts: (string | false | null | undefined)[]) =>
  parts.filter(Boolean).join(" ");
