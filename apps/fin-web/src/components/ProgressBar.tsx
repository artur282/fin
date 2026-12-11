import { clampPercent } from "../lib/progress";

const TONE_CLASSES = {
  teal: "bg-teal-600",
  amber: "bg-amber-500",
  red: "bg-red-600",
} as const;

export function ProgressBar({
  percent,
  label,
  tone = "teal",
}: {
  /** Raw percent; the bar clamps it to 0-100. */
  percent: number;
  label: string;
  tone?: keyof typeof TONE_CLASSES;
}) {
  const width = clampPercent(percent);
  return (
    <div
      role="progressbar"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={Math.round(width)}
      className="h-2 w-full overflow-hidden rounded-full bg-slate-100"
    >
      <div
        className={`h-full rounded-full transition-[width] ${TONE_CLASSES[tone]}`}
        style={{ width: `${width}%` }}
      />
    </div>
  );
}
