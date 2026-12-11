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
          <CartesianGrid strokeDasharray="2 4" stroke="#e3e3e3" vertical={false} />
          <XAxis
            dataKey="label"
            tickLine={false}
            axisLine={{ stroke: "#111111" }}
            tick={{ fill: "#5f5f5f", fontSize: 11 }}
          />
          <YAxis
            width={96}
            tickLine={false}
            axisLine={false}
            tick={{ fill: "#5f5f5f", fontSize: 11 }}
            tickFormatter={(value: number) => formatMinor(value, currency)}
          />
          <Tooltip
            formatter={(value: unknown) => {
              if (Array.isArray(value)) {
                const [lower, upper] = value as [number, number];
                return formatMinor(lower, currency) + " – " + formatMinor(upper, currency);
              }
              return formatMinor(Number(value), currency);
            }}
            contentStyle={{
              border: "2px solid #111111",
              borderRadius: 0,
              background: "#ffffff",
              fontSize: 12,
            }}
          />
          <Area
            dataKey="band"
            name="Observed range"
            stroke="#111111"
            fill="#e3e3e3"
            fillOpacity={0.8}
          />
          <Line
            dataKey="netMinor"
            name="Expected net"
            stroke="#e23b2e"
            strokeWidth={2}
            dot={{ r: 3, fill: "#e23b2e", stroke: "#e23b2e" }}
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
