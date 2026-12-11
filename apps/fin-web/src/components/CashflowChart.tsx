import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";

import { formatMinor, type MonthBucket } from "../lib/money";
import { EmptyState } from "./ui";

export function CashflowChart({
  buckets,
  currency,
  hasTransactions,
}: {
  buckets: MonthBucket[];
  currency: string;
  hasTransactions: boolean;
}) {
  if (!hasTransactions) {
    return (
      <EmptyState
        title="No transactions in the last 6 months"
        description="Add transactions to see monthly net cashflow computed from your real data."
      />
    );
  }

  return (
    <figure>
      <ResponsiveContainer width="100%" height={240}>
        <BarChart data={buckets} margin={{ top: 8, right: 8, bottom: 0, left: 0 }}>
          <CartesianGrid strokeDasharray="2 4" stroke="#e3e3e3" vertical={false} />
          <XAxis
            dataKey="label"
            tickLine={false}
            axisLine={{ stroke: "#111111" }}
            tick={{ fill: "#5f5f5f", fontSize: 11 }}
          />
          <YAxis
            width={84}
            tickLine={false}
            axisLine={false}
            tick={{ fill: "#5f5f5f", fontSize: 11 }}
            tickFormatter={(value: number) => formatMinor(value, currency)}
          />
          <Tooltip
            formatter={(value) => formatMinor(Number(value), currency)}
            labelFormatter={(label) => String(label)}
            contentStyle={{
              border: "2px solid #111111",
              borderRadius: 0,
              background: "#ffffff",
              fontSize: 12,
            }}
          />
          <Bar dataKey="netMinor" name="Net" radius={0}>
            {buckets.map((bucket) => (
              <Cell
                key={bucket.key}
                fill={bucket.netMinor < 0 ? "#e23b2e" : "#111111"}
              />
            ))}
          </Bar>
        </BarChart>
      </ResponsiveContainer>
      <figcaption className="sr-only">
        Monthly net cashflow in {currency}. Negative months are signal red, positive months are
        black.
      </figcaption>
      <ul className="sr-only">
        {buckets.map((bucket) => (
          <li key={bucket.key}>
            {bucket.label}: {formatMinor(bucket.netMinor, currency)}
          </li>
        ))}
      </ul>
    </figure>
  );
}
