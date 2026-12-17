import { formatDate } from "../lib/format";
import { formatMinor } from "../lib/money";
import type { Account, Category, Transaction } from "../lib/types";

export function TransactionTable({
  transactions,
  accounts,
  categories,
}: {
  transactions: readonly Transaction[];
  accounts: readonly Account[];
  categories: readonly Category[];
}) {
  const accountNames = new Map(accounts.map((account) => [account.id, account.name]));
  const categoryNames = new Map(categories.map((category) => [category.id, category.name]));

  return (
    <div className="overflow-x-auto">
      <table className="min-w-full divide-y divide-[#111] text-sm">
        <caption className="sr-only">Transactions</caption>
        <thead>
          <tr className="text-left text-[10px] font-bold uppercase tracking-[0.12em] text-[#5f5f5f]">
            <th scope="col" className="whitespace-nowrap py-2 pr-4">
              Date
            </th>
            <th scope="col" className="py-2 pr-4">
              Description
            </th>
            <th scope="col" className="hidden py-2 pr-4 lg:table-cell">
              Account
            </th>
            <th scope="col" className="hidden py-2 pr-4 lg:table-cell">
              Category
            </th>
            <th scope="col" className="py-2 pl-4 text-right">
              Amount
            </th>
          </tr>
        </thead>
        <tbody className="divide-y divide-[#e3e3e3]">
          {transactions.map((transaction) => {
            const primary = transaction.counterparty ?? transaction.description ?? "No description";
            const secondary =
              transaction.counterparty && transaction.description
                ? transaction.description
                : null;
            const categoryName = transaction.category_id
              ? (categoryNames.get(transaction.category_id) ?? "Unknown category")
              : "—";
            return (
              <tr key={transaction.id} className="align-top">
                <td className="whitespace-nowrap py-2 pr-4 text-[11px] text-[#5f5f5f]">
                  {formatDate(transaction.date)}
                </td>
                <td className="py-2 pr-4">
                  <span className="block max-w-[18rem] truncate font-medium text-[#111]">
                    {primary}
                  </span>
                  {secondary ? (
                    <span className="block max-w-[18rem] truncate text-xs text-[#5f5f5f]">
                      {secondary}
                    </span>
                  ) : null}
                </td>
                <td className="hidden py-2 pr-4 text-[#5f5f5f] lg:table-cell">
                  {accountNames.get(transaction.account_id) ?? "Unknown account"}
                </td>
                <td className="hidden py-2 pr-4 text-[#5f5f5f] lg:table-cell">{categoryName}</td>
                <td
                  className={[
                    "whitespace-nowrap py-2 pl-4 text-right font-semibold tabular-nums",
                    transaction.amount_minor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]",
                  ].join(" ")}
                >
                  {formatMinor(transaction.amount_minor, transaction.currency)}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
