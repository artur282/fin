import { formatDate } from "../lib/format";
import { t } from "../lib/i18n";
import { formatMinor } from "../lib/money";
import type { Account, Category, Transaction } from "../lib/types";

export function TransactionTable({
  transactions,
  accounts,
  categories,
  onEdit,
  onDelete,
}: {
  transactions: readonly Transaction[];
  accounts: readonly Account[];
  categories: readonly Category[];
  onEdit?: (transaction: Transaction) => void;
  onDelete?: (transaction: Transaction) => void;
}) {
  const accountNames = new Map(accounts.map((account) => [account.id, account.name]));
  const categoryNames = new Map(categories.map((category) => [category.id, category.name]));
  const showActions = onEdit !== undefined || onDelete !== undefined;
  const hasTransferRows = transactions.some((transaction) => transaction.transfer_id);

  return (
    <div className="overflow-x-auto">
      <table className="min-w-full divide-y divide-[#111] text-sm">
        <caption className="sr-only">{t("Transactions")}</caption>
        <thead>
          <tr className="text-left text-[10px] font-bold uppercase tracking-[0.12em] text-[#5f5f5f]">
            <th scope="col" className="whitespace-nowrap py-2 pr-4">
              {t("Date")}
            </th>
            <th scope="col" className="py-2 pr-4">
              {t("Description")}
            </th>
            <th scope="col" className="hidden py-2 pr-4 lg:table-cell">
              {t("Account")}
            </th>
            <th scope="col" className="hidden py-2 pr-4 lg:table-cell">
              {t("Category")}
            </th>
            <th scope="col" className="py-2 pl-4 text-right">
              {t("Amount")}
            </th>
            {showActions ? (
              <th scope="col" className="py-2 pl-4 text-right">
                {t("Actions")}
              </th>
            ) : null}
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
            const locked = Boolean(transaction.transfer_id);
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
                  {locked ? (
                    <span className="block text-[10px] font-bold uppercase tracking-[0.06em] text-[#5f5f5f]">
                      {t("Transfer")}
                    </span>
                  ) : null}
                </td>
                <td className="hidden py-2 pr-4 text-[#5f5f5f] lg:table-cell">
                  {accountNames.get(transaction.account_id) ?? t("Unknown account")}
                </td>
                <td className="hidden py-2 pr-4 text-[#5f5f5f] lg:table-cell">{t(categoryName)}</td>
                <td
                  className={[
                    "whitespace-nowrap py-2 pl-4 text-right font-semibold tabular-nums",
                    transaction.amount_minor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]",
                  ].join(" ")}
                >
                  {formatMinor(transaction.amount_minor, transaction.currency)}
                </td>
                {showActions ? (
                  <td className="whitespace-nowrap py-2 pl-4 text-right">
                    {locked ? (
                      <span className="text-[10px] uppercase tracking-[0.06em] text-[#5f5f5f]">
                        {t("Linked")}
                      </span>
                    ) : (
                      <div className="flex justify-end gap-2">
                        {onEdit ? (
                          <button
                            type="button"
                            className="border-2 border-[#111] px-2 py-1 text-[10px] font-bold uppercase tracking-[0.08em] hover:bg-[#111] hover:text-white"
                            onClick={() => onEdit(transaction)}
                          >
                            {t("Edit")}
                          </button>
                        ) : null}
                        {onDelete ? (
                          <button
                            type="button"
                            className="border-2 border-[#c7261b] px-2 py-1 text-[10px] font-bold uppercase tracking-[0.08em] text-[#c7261b] hover:bg-[#c7261b] hover:text-white"
                            onClick={() => onDelete(transaction)}
                          >
                            {t("Delete")}
                          </button>
                        ) : null}
                      </div>
                    )}
                  </td>
                ) : null}
              </tr>
            );
          })}
        </tbody>
      </table>
      {hasTransferRows && showActions ? (
        <p className="mt-2 text-xs text-slate-500">
          Transfer rows are linked pairs and cannot be edited or deleted individually.
        </p>
      ) : null}
    </div>
  );
}
