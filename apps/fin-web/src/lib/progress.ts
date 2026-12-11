/**
 * Progress-bar helpers. Bars can only render 0-100%, but the underlying
 * percents may be higher (an over-budget month) or negative (a negative goal
 * balance), so every width goes through these clamps.
 */

export function clampPercent(value: number): number {
  if (!Number.isFinite(value)) {
    return 0;
  }
  return Math.min(100, Math.max(0, value));
}

/** Round the share of a positive target; 0 when the target is not positive. */
export function progressPercent(progressMinor: number, targetMinor: number): number {
  if (!Number.isFinite(progressMinor) || !Number.isFinite(targetMinor) || targetMinor <= 0) {
    return 0;
  }
  return clampPercent(Math.round((progressMinor * 100) / targetMinor));
}
