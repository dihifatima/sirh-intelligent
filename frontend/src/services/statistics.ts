/** Rolling N-day window ending at the latest store load or change. */
export function inPeriod(value: string, days: number, asOf: number): boolean {
  const timestamp = Date.parse(value);
  return timestamp >= asOf - days * 86400000 && timestamp <= asOf;
}
