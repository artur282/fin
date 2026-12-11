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

/**
 * Whole months from today to the target date. A partial month counts as one,
 * so a goal due next month still asks for a monthly contribution today.
 */
export function monthsUntil(targetDate: string, today: Date = new Date()): number {
  const target = new Date(`${targetDate}T00:00:00`);
  if (Number.isNaN(target.getTime())) {
    return 0;
  }
  const months =
    (target.getFullYear() - today.getFullYear()) * 12 +
    (target.getMonth() - today.getMonth());
  if (target.getDate() > today.getDate()) {
    return Math.max(0, months + 1);
  }
  return Math.max(0, months);
}

/** How much to save each month to reach the target; 0 when already reached or due. */
export function requiredMonthlyMinor(
  progressMinor: number,
  targetMinor: number,
  targetDate: string,
  today: Date = new Date(),
): number {
  const remaining = targetMinor - progressMinor;
  if (!Number.isFinite(remaining) || remaining <= 0) {
    return 0;
  }
  const months = monthsUntil(targetDate, today);
  if (months <= 0) {
    return 0;
  }
  return Math.ceil(remaining / months);
}
