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
          <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" vertical={false} />
          <XAxis dataKey="label" tickLine={false} axisLine={false} fontSize={12} />
          <YAxis
            width={84}
            tickLine={false}
            axisLine={false}
            fontSize={12}
            tickFormatter={(value: number) => formatMinor(value, currency)}
          />
          <Tooltip
            formatter={(value) => formatMinor(Number(value), currency)}
            labelFormatter={(label) => String(label)}
          />
          <Bar dataKey="netMinor" name="Net" radius={[4, 4, 0, 0]}>
            {buckets.map((bucket) => (
              <Cell
                key={bucket.key}
                fill={bucket.netMinor < 0 ? "#dc2626" : "#0f766e"}
              />
            ))}
          </Bar>
        </BarChart>
      </ResponsiveContainer>
      <figcaption className="sr-only">
        Monthly net cashflow in {currency}. Negative months are red, positive months are teal.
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
