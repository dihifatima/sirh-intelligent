/** Geometry only. Input indices are chronological and are NEVER sorted here. */
export type JourneyPoint = {
  index: number;
  row: number;
  x: number;
  y: number;
  labelWidth: number;
};
export function careerCurve(count: number): string {
  return careerLayout(count, 800).path;
}
export type JourneySegment = {
  from: JourneyPoint;
  to: JourneyPoint;
  c1: { x: number; y: number };
  c2: { x: number; y: number };
  turn: boolean;
};
export function careerLayout(count: number, availableWidth: number) {
  const width = Math.max(
    200,
    Number.isFinite(availableWidth) ? availableWidth : 800,
  );
  const columns =
    width < 280
      ? 1
      : width < 600
        ? 2
        : Math.min(5, Math.max(2, Math.floor(width / 220)));
  const cell = (width - 40) / columns;
  const rows = Math.ceil(count / columns);
  const points: JourneyPoint[] = Array.from({ length: count }, (_, index) => {
    const row = Math.floor(index / columns),
      offset = index % columns;
    const col = row % 2 ? columns - 1 - offset : offset;
    return {
      index,
      row,
      x: 20 + cell * (col + 0.5),
      y: 150 + row * 210 + (offset % 2 ? 16 : -16),
      labelWidth: Math.min(210, cell - 14),
    };
  });
  const segments: JourneySegment[] = points.slice(1).map((to, i) => {
    const from = points[i],
      turn = from.row !== to.row;
    const direction = from.row % 2 ? -1 : 1;
    const reach = turn
      ? Math.min(cell / 2, 48) * direction
      : (to.x - from.x) / 3;
    return {
      from,
      to,
      turn,
      c1: { x: from.x + reach, y: from.y },
      c2: { x: turn ? to.x + reach : to.x - reach, y: to.y },
    };
  });
  let path = points.length
    ? `M ${points[0].x - 18} ${points[0].y} C ${points[0].x - 12} ${points[0].y} ${points[0].x - 6} ${points[0].y} ${points[0].x} ${points[0].y}`
    : "";
  for (const s of segments)
    if (s.turn) {
      // Go around the label column, then approach the next node horizontally.
      const edge = s.from.row % 2 ? 8 : width - 8;
      path += ` C ${edge} ${s.from.y} ${edge} ${s.from.y} ${edge} ${s.from.y + 32} L ${edge} ${s.to.y - 32} C ${edge} ${s.to.y} ${edge} ${s.to.y} ${s.to.x} ${s.to.y}`;
    } else
      path += ` C ${s.c1.x} ${s.c1.y} ${s.c2.x} ${s.c2.y} ${s.to.x} ${s.to.y}`;
  const arrows = segments
    .filter((s) => !s.turn)
    .map((s) => {
      // Cubic midpoint and tangent; arrow lies directly on the trajectory.
      const x = (s.from.x + 3 * s.c1.x + 3 * s.c2.x + s.to.x) / 8;
      const y = (s.from.y + 3 * s.c1.y + 3 * s.c2.y + s.to.y) / 8;
      const angle =
        (Math.atan2(
          s.to.y + s.c2.y - s.c1.y - s.from.y,
          s.to.x + s.c2.x - s.c1.x - s.from.x,
        ) *
          180) /
        Math.PI;
      return { x, y, angle };
    });
  return {
    width,
    height: rows ? rows * 210 : 0,
    columns,
    points,
    segments,
    path,
    arrows,
  };
}
