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
      <table className="min-w-full divide-y divide-slate-200 text-sm">
        <caption className="sr-only">Transactions</caption>
        <thead>
          <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
            <th scope="col" className="whitespace-nowrap py-2 pr-4">
              Date
            </th>
            <th scope="col" className="py-2 pr-4">
              Description
            </th>
            <th scope="col" className="hidden py-2 pr-4 sm:table-cell">
              Account
            </th>
            <th scope="col" className="hidden py-2 pr-4 md:table-cell">
              Category
            </th>
            <th scope="col" className="py-2 pl-4 text-right">
              Amount
            </th>
          </tr>
        </thead>
        <tbody className="divide-y divide-slate-100">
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
                <td className="whitespace-nowrap py-2 pr-4 text-slate-600">
                  {formatDate(transaction.date)}
                </td>
                <td className="py-2 pr-4">
                  <span className="block max-w-[18rem] truncate font-medium text-slate-900">
                    {primary}
                  </span>
                  {secondary ? (
                    <span className="block max-w-[18rem] truncate text-xs text-slate-500">
                      {secondary}
                    </span>
                  ) : null}
                </td>
                <td className="hidden py-2 pr-4 text-slate-600 sm:table-cell">
                  {accountNames.get(transaction.account_id) ?? "Unknown account"}
                </td>
                <td className="hidden py-2 pr-4 text-slate-600 md:table-cell">{categoryName}</td>
                <td
                  className={`whitespace-nowrap py-2 pl-4 text-right font-medium tabular-nums ${
                    transaction.amount_minor < 0 ? "text-red-700" : "text-teal-700"
                  }`}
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
