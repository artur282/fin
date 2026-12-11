import {
  Area,
  CartesianGrid,
  ComposedChart,
  Line,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";

import { formatMinor } from "../lib/money";
import type { ForecastChartRow } from "../lib/reports";
import { EmptyState } from "./ui";

export function ForecastChart({
  rows,
  currency,
}: {
  rows: ForecastChartRow[];
  currency: string;
}) {
  if (rows.length === 0) {
    return (
      <EmptyState
        title="No projected months"
        description="The forecast returned no months for this horizon."
      />
    );
  }

  return (
    <figure>
      <ResponsiveContainer width="100%" height={280}>
        <ComposedChart data={rows} margin={{ top: 8, right: 8, bottom: 0, left: 0 }}>
          <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" vertical={false} />
          <XAxis dataKey="label" tickLine={false} axisLine={false} fontSize={12} />
          <YAxis
            width={96}
            tickLine={false}
            axisLine={false}
            fontSize={12}
            tickFormatter={(value: number) => formatMinor(value, currency)}
          />
          <Tooltip
            formatter={(value: unknown) => {
              if (Array.isArray(value)) {
                const [lower, upper] = value as [number, number];
                return `${formatMinor(lower, currency)} – ${formatMinor(upper, currency)}`;
              }
              return formatMinor(Number(value), currency);
            }}
          />
          <Area
            dataKey="band"
            name="Observed range"
            stroke="#99f6e4"
            fill="#ccfbf1"
            fillOpacity={0.6}
          />
          <Line
            dataKey="netMinor"
            name="Expected net"
            stroke="#0f766e"
            strokeWidth={2}
            dot={{ r: 3 }}
          />
        </ComposedChart>
      </ResponsiveContainer>
      <figcaption className="sr-only">
        Expected monthly net cashflow in {currency} with the lower and upper observed range.
      </figcaption>
      <ul className="sr-only">
        {rows.map((row) => (
          <li key={row.key}>
            {row.label}: net {formatMinor(row.netMinor, currency)}, range{" "}
            {formatMinor(row.band[0], currency)} to {formatMinor(row.band[1], currency)}
          </li>
        ))}
      </ul>
    </figure>
  );
}
