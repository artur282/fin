import { clampPercent } from "../lib/progress";

const TONE_CLASSES = {
  teal: "bg-[#111111]",
  amber: "bg-[#b36b00]",
  red: "bg-[#e23b2e]",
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
      className="h-2 w-full overflow-hidden rounded-none bg-[#f4f4f4]"
    >
      <div
        className={["h-full rounded-none transition-[width]", TONE_CLASSES[tone]].join(" ")}
        style={{ width: width + "%" }}
      />
    </div>
  );
}
