/** Normalized subscription costs for the UI, using the same integer math as the API. */

export function monthlyEquivalentMinor(amountMinor: number, cadence: string): number {
  if (cadence === "weekly") return (amountMinor * 52) / 12;
  if (cadence === "quarterly") return amountMinor / 3;
  if (cadence === "yearly") return amountMinor / 12;
  return amountMinor;
}

export function annualEquivalentMinor(amountMinor: number, cadence: string): number {
  if (cadence === "weekly") return amountMinor * 52;
  if (cadence === "monthly") return amountMinor * 12;
  if (cadence === "quarterly") return amountMinor * 4;
  return amountMinor;
}
