import { useEffect, useMemo, useState, type FormEvent } from "react";

import {
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { formatMinor, parseAmountToMinor, normalizeCurrency, isValidCurrencyCode } from "../lib/money";
import { currentMonthIso } from "../lib/reports";
import type {
  Account,
  Allocation,
  Category,
  Investment,
  InvestmentList,
  PlanVsReal,
  PlannedEvent,
  PlanningSettings,
  Projection,
  Reminder,
  Runway,
  TransferResult,
} from "../lib/types";

function isoFromNow(days: number): string {
  const date = new Date();
  date.setDate(date.getDate() + days);
  const month = String(date.getMonth() + 1).padStart(2, "0");
  const day = String(date.getDate()).padStart(2, "0");
  return `${date.getFullYear()}-${month}-${day}`;
}

function defaultCurrency(currency: string | undefined): string {
  return currency && currency.trim() ? currency.trim().toUpperCase() : "EUR";
}

function PlanLocalOnly() {
  return (
    <>
      <PageHeader
        title="Plan"
        description="Allocation, future events, scenarios, runway, reminders and investments."
      />
      <Card
        title="Local profile"
        description="Planning is not available in a device-only profile yet."
      >
        <EmptyState
          title="Planning needs a server connection"
          description="This device-only profile keeps your accounts, transactions, budgets and goals working. Connect a server from Settings to use the planning framework."
        />
      </Card>
    </>
  );
}

export function PlanPage() {
  const { mode } = useAuth();
  if (mode === "local") {
    return <PlanLocalOnly />;
  }
  return <ServerPlanPage />;
}

function ServerPlanPage() {
  const { user } = useAuth();
  const baseCurrency = defaultCurrency(user?.base_currency);
  const month = useMemo(() => currentMonthIso(), []);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [allocation, setAllocation] = useState<Allocation | null>(null);
  const [settings, setSettings] = useState<PlanningSettings | null>(null);
  const [settingsForm, setSettingsForm] = useState({ needs: "50", wants: "30", savings: "20", expected: "" });
  const [categories, setCategories] = useState<Category[]>([]);
  const [accounts, setAccounts] = useState<Account[]>([]);

  const [events, setEvents] = useState<PlannedEvent[]>([]);
  const [eventForm, setEventForm] = useState({
    name: "",
    date: isoFromNow(30),
    direction: "expense",
    amount: "",
    currency: baseCurrency,
    scenario: "base",
    recurrence: "none",
    include: true,
    account_id: "",
  });

  const [projectionTo, setProjectionTo] = useState(isoFromNow(60));
  const [projectionScenario, setProjectionScenario] = useState("base");
  const [projection, setProjection] = useState<Projection | null>(null);

  const [planFrom, setPlanFrom] = useState(month);
  const [planTo, setPlanTo] = useState(month);
  const [planCurrency, setPlanCurrency] = useState("");
  const [planVsReal, setPlanVsReal] = useState<PlanVsReal | null>(null);

  const [runway, setRunway] = useState<Runway | null>(null);
  const [reminders, setReminders] = useState<Reminder[]>([]);
  const [reminderForm, setReminderForm] = useState({ title: "", due_date: isoFromNow(7), cadence: "none" });

  const [investments, setInvestments] = useState<InvestmentList | null>(null);
  const [investmentForm, setInvestmentForm] = useState({
    name: "",
    asset_class: "fund",
    currency: baseCurrency,
    invested: "",
    current: "",
  });

  const [transferForm, setTransferForm] = useState({
    from_account_id: "",
    to_account_id: "",
    date: isoFromNow(0),
    amount: "",
    to_amount: "",
    description: "",
  });
  const [transferResult, setTransferResult] = useState<TransferResult | null>(null);

  function showFailure(caught: unknown) {
    const info: ErrorInfo = describeError(caught);
    setError(info.message);
  }

  async function loadCore() {
    try {
      setError(null);
      const [alloc, cfg, cats, accts, evs, rs, invs] = await Promise.all([
        api.allocation(month, undefined),
        api.planningSettings(),
        api.categories(),
        api.accounts(),
        api.plannedEvents(),
        api.reminders(),
        api.investments(),
      ]);
      setAllocation(alloc);
      setSettings(cfg);
      setSettingsForm({
        needs: String(cfg.needs_pct),
        wants: String(cfg.wants_pct),
        savings: String(cfg.savings_pct),
        expected: cfg.expected_monthly_income_minor != null ? String(cfg.expected_monthly_income_minor / 100) : "",
      });
      setCategories(cats);
      const active = accts.filter((account) => !account.archived_at);
      setAccounts(active);
      setTransferForm((current) => ({
        ...current,
        from_account_id: current.from_account_id || active[0]?.id || "",
        to_account_id: current.to_account_id || active[1]?.id || active[0]?.id || "",
      }));
      setEventForm((current) => ({
        ...current,
        account_id: current.account_id || active[0]?.id || "",
      }));
      setEvents(evs);
      setReminders(rs);
      setInvestments(invs);
    } catch (caught) {
      showFailure(caught);
    }
  }

  useEffect(() => {
    void loadCore();
  }, []);

  async function saveSettings(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      const needs = Number(settingsForm.needs);
      const wants = Number(settingsForm.wants);
      const savings = Number(settingsForm.savings);
      if (![needs, wants, savings].every((value) => Number.isInteger(value) && value >= 0) || needs + wants + savings !== 100) {
        setError("Needs, wants and savings percentages must be whole numbers that add up to 100.");
        return;
      }
      const expected = settingsForm.expected.trim() === "" ? null : parseAmountToMinor(settingsForm.expected, baseCurrency);
      const updated = await api.updatePlanningSettings({
        needs_pct: needs,
        wants_pct: wants,
        savings_pct: savings,
        expected_monthly_income_minor: expected,
      });
      setSettings(updated);
      setAllocation(await api.allocation(month, undefined));
      setNotice("Allocation settings saved.");
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function changeBucket(category: Category, bucket: string) {
    try {
      setError(null);
      const updated = await api.updateCategoryBucket(category.id, (bucket || null) as "needs" | "wants" | "savings" | null);
      setCategories((rows) => rows.map((row) => (row.id === updated.id ? updated : row)));
      setAllocation(await api.allocation(month, undefined));
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function createEvent(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      const amount = parseAmountToMinor(transferAmount(eventForm.amount), eventForm.currency);
      if (amount <= 0) throw new Error("Amount must be greater than zero.");
      await api.createPlannedEvent({
        name: eventForm.name.trim(),
        date: eventForm.date,
        direction: eventForm.direction === "income" ? "income" : "expense",
        amount_minor: amount,
        currency: eventForm.currency,
        scenario: eventForm.scenario.trim() || "base",
        recurrence: eventForm.recurrence as PlannedEvent["recurrence"],
        include_in_projection: eventForm.include,
        account_id: eventForm.account_id || null,
      });
      setEventForm({ ...eventForm, name: "", amount: "" });
      setEvents(await api.plannedEvents());
      setNotice("Planned event created.");
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function withReload(action: () => Promise<unknown>, message: string) {
    try {
      setError(null);
      await action();
      setEvents(await api.plannedEvents());
      setNotice(message);
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function loadProjection(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      setProjection(await api.planningProjection(projectionTo, projectionScenario.trim() || "base"));
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function loadPlanVsReal(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      setPlanVsReal(await api.planVsReal(planFrom, planTo, planCurrency || undefined));
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function loadRunway() {
    try {
      setError(null);
      setRunway(await api.runway());
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function addReminder(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      await api.createReminder({ title: reminderForm.title.trim(), due_date: reminderForm.due_date, cadence: reminderForm.cadence as Reminder["cadence"] });
      setReminderForm({ ...reminderForm, title: "" });
      setReminders(await api.reminders());
      setNotice("Reminder created.");
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function addInvestment(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      const invested = parseAmountToMinor(investmentForm.invested, investmentForm.currency);
      const current = parseAmountToMinor(investmentForm.current, investmentForm.currency);
      await api.createInvestment({
        name: investmentForm.name.trim(),
        asset_class: investmentForm.asset_class as Investment["asset_class"],
        invested_minor: invested,
        current_value_minor: current,
        currency: investmentForm.currency,
      });
      setInvestmentForm({ ...investmentForm, name: "", invested: "", current: "" });
      setInvestments(await api.investments());
      setNotice("Investment created.");
    } catch (caught) {
      showFailure(caught);
    }
  }

  async function submitTransfer(event: FormEvent) {
    event.preventDefault();
    try {
      setError(null);
      const from = accounts.find((account) => account.id === transferForm.from_account_id);
      const to = accounts.find((account) => account.id === transferForm.to_account_id);
      if (!from || !to) throw new Error("Choose both accounts.");
      if (from.id === to.id) throw new Error("Choose two different accounts.");
      const amount = parseAmountToMinor(transferForm.amount, from.currency);
      if (amount <= 0) throw new Error("Amount must be greater than zero.");
      let toAmount: number | null = null;
      if (transferForm.to_amount.trim() !== "") {
        toAmount = parseAmountToMinor(transferForm.to_amount, to.currency);
        if (toAmount <= 0) throw new Error("Target amount must be greater than zero.");
      }
      const result = await api.createTransfer({
        from_account_id: from.id,
        to_account_id: to.id,
        date: transferForm.date,
        amount_minor: amount,
        to_amount_minor: toAmount,
        description: transferForm.description.trim() || null,
      });
      setTransferResult(result);
      setNotice("Transfer created.");
    } catch (caught) {
      showFailure(caught);
    }
  }

  function transferAmount(value: string): string {
    return value.trim();
  }

  const currencyValid = planCurrency.trim() === "" || isValidCurrencyCode(normalizeCurrency(planCurrency));

  return (
    <>
      <PageHeader title="Plan" description="Allocation, future events, scenarios, runway, reminders and investments." />
      {error ? <div className="mb-4"><ErrorBanner message={error} /></div> : null}
      {notice ? <p role="status" className="mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]">{notice}</p> : null}

      <div className="space-y-4">
        <Card title="Allocation" description="Monthly income split into needs, wants and savings.">
          {allocation ? (
            <div className="grid gap-3 sm:grid-cols-2">
              <div><p className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">Income</p><p className="text-xl font-black">{formatMinor(allocation.income_minor, allocation.currency)}</p></div>
              {[allocation.needs, allocation.wants, allocation.savings].map((bucket) => (
                <div key={bucket.bucket} className="border-2 border-[#111] p-2">
                  <p className="text-[10px] font-bold uppercase">{bucket.bucket} · {bucket.pct}%</p>
                  <p className="text-sm">Target {formatMinor(bucket.target_minor, allocation.currency)} · Spent {formatMinor(bucket.spent_minor, allocation.currency)}</p>
                  <p className="text-xs text-[#5f5f5f]">Remaining {formatMinor(bucket.remaining_minor, allocation.currency)}</p>
                </div>
              ))}
              <div><p className="text-[10px] font-bold uppercase text-[#5f5f5f]">Pocket</p><p className="text-lg font-bold">{formatMinor(allocation.pocket_minor, allocation.currency)}</p></div>
              <div><p className="text-[10px] font-bold uppercase text-[#5f5f5f]">Goals required / month</p><p>{formatMinor(allocation.goals_required_monthly_minor, allocation.currency)}</p></div>
            </div>
          ) : <Spinner label="Loading allocation" />}
          <form className="mt-4 grid gap-3 sm:grid-cols-4" onSubmit={saveSettings}>
            <TextField label="Needs %" value={settingsForm.needs} onChange={(e) => setSettingsForm({ ...settingsForm, needs: e.target.value })} />
            <TextField label="Wants %" value={settingsForm.wants} onChange={(e) => setSettingsForm({ ...settingsForm, wants: e.target.value })} />
            <TextField label="Savings %" value={settingsForm.savings} onChange={(e) => setSettingsForm({ ...settingsForm, savings: e.target.value })} />
            <TextField label={`Expected income (${baseCurrency})`} value={settingsForm.expected} onChange={(e) => setSettingsForm({ ...settingsForm, expected: e.target.value })} />
            <div className="sm:col-span-4"><Button type="submit" disabled={!settings}>Save allocation settings</Button></div>
          </form>
          <div className="mt-4">
            <p className="mb-2 text-[10px] font-bold uppercase tracking-[0.14em]">Category buckets</p>
            <div className="grid gap-2 sm:grid-cols-2">
              {categories.map((category) => (
                <div key={category.id} className="flex items-center gap-2">
                  <span className="min-w-0 flex-1 truncate text-sm">{category.name}</span>
                  <select className="border-2 border-[#111] bg-white px-2 py-1 text-xs" value={category.bucket ?? ""} onChange={(e) => void changeBucket(category, e.target.value)}>
                    <option value="">Unassigned</option>
                    <option value="needs">Needs</option>
                    <option value="wants">Wants</option>
                    <option value="savings">Savings</option>
                  </select>
                </div>
              ))}
            </div>
          </div>
        </Card>

        <Card title="Planned events" description="Future income or expenses, optionally recurring and grouped by scenario.">
          {events.length === 0 ? <EmptyState title="No planned events" description="Add a future income or expense below." /> : (
            <div className="space-y-2">
              {events.map((event) => (
                <div key={event.id} className="flex flex-wrap items-center gap-2 border-2 border-[#111] p-2">
                  <div className="min-w-0 flex-1">
                    <p className="font-bold">{event.name}</p>
                    <p className="text-xs text-[#5f5f5f]">{event.date} · {event.direction} · {formatMinor(event.amount_minor, event.currency)} · {event.scenario} · {event.recurrence} · {event.status}</p>
                  </div>
                  {event.status !== "settled" && event.status !== "cancelled" ? (
                    <>
                      <Button variant="secondary" onClick={() => void withReload(() => api.settlePlannedEvent(event.id), "Planned event settled.")}>Settle</Button>
                      <Button variant="secondary" onClick={() => void withReload(() => api.postPlannedEvent(event.id), "Planned event posted.")}>Post</Button>
                    </>
                  ) : null}
                  <Button variant="danger" onClick={() => void withReload(() => api.deletePlannedEvent(event.id), "Planned event deleted.")}>Delete</Button>
                </div>
              ))}
            </div>
          )}
          <form className="mt-4 grid gap-3 sm:grid-cols-4" onSubmit={createEvent}>
            <TextField label="Name" required value={eventForm.name} onChange={(e) => setEventForm({ ...eventForm, name: e.target.value })} />
            <TextField label="Date" type="date" required value={eventForm.date} onChange={(e) => setEventForm({ ...eventForm, date: e.target.value })} />
            <SelectField label="Direction" value={eventForm.direction} onChange={(e) => setEventForm({ ...eventForm, direction: e.target.value })}>
              <option value="expense">Expense</option><option value="income">Income</option>
            </SelectField>
            <TextField label="Amount" required value={eventForm.amount} onChange={(e) => setEventForm({ ...eventForm, amount: e.target.value })} />
            <TextField label="Currency" value={eventForm.currency} onChange={(e) => setEventForm({ ...eventForm, currency: normalizeCurrency(e.target.value) })} />
            <SelectField label="Account" value={eventForm.account_id} onChange={(e) => setEventForm({ ...eventForm, account_id: e.target.value })}>
              <option value="">No account</option>
              {accounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name} ({account.currency})
                </option>
              ))}
            </SelectField>
            <TextField label="Scenario" value={eventForm.scenario} onChange={(e) => setEventForm({ ...eventForm, scenario: e.target.value })} />
            <SelectField label="Recurrence" value={eventForm.recurrence} onChange={(e) => setEventForm({ ...eventForm, recurrence: e.target.value })}>
              <option value="none">None</option><option value="weekly">Weekly</option><option value="monthly">Monthly</option><option value="quarterly">Quarterly</option><option value="yearly">Yearly</option>
            </SelectField>
            <div className="flex items-end"><Button type="submit">Add event</Button></div>
          </form>
        </Card>

        <Card title="Projection" description="Per-scenario balance from today to a target date.">
          <form className="grid gap-3 sm:grid-cols-3" onSubmit={loadProjection}>
            <TextField label="To date" type="date" value={projectionTo} onChange={(e) => setProjectionTo(e.target.value)} />
            <TextField label="Scenario" value={projectionScenario} onChange={(e) => setProjectionScenario(e.target.value)} />
            <div className="flex items-end"><Button type="submit">Load projection</Button></div>
          </form>
          {projection ? (
            <div className="mt-3 space-y-2">
              {projection.currencies.length === 0 ? <p className="text-sm text-[#5f5f5f]">No balances yet.</p> : projection.currencies.map((row) => (
                <div key={row.currency} className="border-2 border-[#111] p-2">
                  <p className="font-bold">{row.currency}: {formatMinor(row.projected_minor, row.currency)}</p>
                  <p className="text-xs text-[#5f5f5f]">Starting {formatMinor(row.starting_minor, row.currency)} · income {formatMinor(row.planned_income_minor, row.currency)} · expenses {formatMinor(row.planned_expenses_minor, row.currency)} · {row.events.length} events</p>
                </div>
              ))}
            </div>
          ) : null}
        </Card>

        <Card title="Plan vs real" description="Monthly actual flows compared with planned events.">
          <form className="grid gap-3 sm:grid-cols-4" onSubmit={loadPlanVsReal}>
            <TextField label="From month" type="month" value={planFrom} onChange={(e) => setPlanFrom(e.target.value)} />
            <TextField label="To month" type="month" value={planTo} onChange={(e) => setPlanTo(e.target.value)} />
            <TextField label="Currency" value={planCurrency} error={currencyValid ? undefined : "Currency must be a 3-10 character uppercase code"} onChange={(e) => setPlanCurrency(e.target.value)} />
            <div className="flex items-end"><Button type="submit" disabled={!currencyValid}>Compare</Button></div>
          </form>
          {planVsReal ? (
            <div className="mt-3 overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead><tr><th>Month</th><th>Actual net</th><th>Planned net</th><th>Difference</th></tr></thead>
                <tbody>
                  {planVsReal.rows.map((row) => (
                    <tr key={row.month}><td>{row.month}</td><td>{formatMinor(row.actual_net_minor, planVsReal.currency)}</td><td>{formatMinor(row.planned_net_minor, planVsReal.currency)}</td><td>{formatMinor(row.difference_minor, planVsReal.currency)}</td></tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : null}
        </Card>

        <Card title="Emergency fund runway" description="Liquid assets divided by essential monthly spending.">
          <Button variant="secondary" onClick={() => void loadRunway()}>Calculate runway</Button>
          {runway ? (
            <div className="mt-3 grid gap-2 sm:grid-cols-3 text-sm">
              <p>Assets: {formatMinor(runway.total_assets_minor, runway.currency)}</p>
              <p>Essential monthly: {formatMinor(runway.monthly_essential_minor, runway.currency)}</p>
              <p>Months covered: {runway.months_covered ?? "—"}</p>
              <p>3-month target: {formatMinor(runway.target_3_months_minor, runway.currency)}</p>
              <p>6-month target: {formatMinor(runway.target_6_months_minor, runway.currency)}</p>
            </div>
          ) : null}
        </Card>

        <Card title="Reminders" description="Recurring review reminders such as subscription audits.">
          {reminders.length === 0 ? <EmptyState title="No reminders" description="Add a reminder below." /> : (
            <div className="space-y-2">
              {reminders.map((reminder) => (
                <div key={reminder.id} className="flex flex-wrap items-center gap-2 border-2 border-[#111] p-2">
                  <div className="min-w-0 flex-1"><p className="font-bold">{reminder.title}</p><p className="text-xs text-[#5f5f5f]">{reminder.due_date} · {reminder.cadence}{reminder.completed_at ? " · completed" : ""}</p></div>
                  <Button variant="secondary" onClick={() => void api.completeReminder(reminder.id).then(async () => setReminders(await api.reminders())).catch(showFailure)}>Complete</Button>
                  <Button variant="danger" onClick={() => void api.deleteReminder(reminder.id).then(async () => setReminders(await api.reminders())).catch(showFailure)}>Delete</Button>
                </div>
              ))}
            </div>
          )}
          <form className="mt-4 grid gap-3 sm:grid-cols-3" onSubmit={addReminder}>
            <TextField label="Title" required value={reminderForm.title} onChange={(e) => setReminderForm({ ...reminderForm, title: e.target.value })} />
            <TextField label="Due date" type="date" required value={reminderForm.due_date} onChange={(e) => setReminderForm({ ...reminderForm, due_date: e.target.value })} />
            <SelectField label="Cadence" value={reminderForm.cadence} onChange={(e) => setReminderForm({ ...reminderForm, cadence: e.target.value })}>
              <option value="none">Once</option><option value="weekly">Weekly</option><option value="monthly">Monthly</option><option value="quarterly">Quarterly</option><option value="yearly">Yearly</option>
            </SelectField>
            <div><Button type="submit">Add reminder</Button></div>
          </form>
        </Card>

        <Card title="Investments" description="Long-term portfolio with invested and current value.">
          {investments && investments.items.length > 0 ? (
            <div className="space-y-2">
              {investments.items.map((item) => (
                <div key={item.id} className="flex flex-wrap items-center gap-2 border-2 border-[#111] p-2">
                  <div className="min-w-0 flex-1"><p className="font-bold">{item.name} {item.symbol ? `(${item.symbol})` : ""}</p><p className="text-xs text-[#5f5f5f]">{item.asset_class} · invested {formatMinor(item.invested_minor, item.currency)} · value {formatMinor(item.current_value_minor, item.currency)} · gain {formatMinor(item.gain_minor, item.currency)}</p></div>
                  <Button variant="danger" onClick={() => void api.deleteInvestment(item.id).then(async () => setInvestments(await api.investments())).catch(showFailure)}>Delete</Button>
                </div>
              ))}
              {investments.totals.map((total) => (
                <p key={total.currency} className="text-xs font-bold">{total.currency}: invested {formatMinor(total.invested_minor, total.currency)} · value {formatMinor(total.current_value_minor, total.currency)} · gain {formatMinor(total.gain_minor, total.currency)}</p>
              ))}
            </div>
          ) : <EmptyState title="No investments" description="Track index funds or other holdings below." />}
          <form className="mt-4 grid gap-3 sm:grid-cols-3" onSubmit={addInvestment}>
            <TextField label="Name" required value={investmentForm.name} onChange={(e) => setInvestmentForm({ ...investmentForm, name: e.target.value })} />
            <SelectField label="Asset class" value={investmentForm.asset_class} onChange={(e) => setInvestmentForm({ ...investmentForm, asset_class: e.target.value })}>
              <option value="fund">Fund</option><option value="etf">ETF</option><option value="stock">Stock</option><option value="crypto">Crypto</option><option value="cash">Cash</option><option value="other">Other</option>
            </SelectField>
            <TextField label="Currency" value={investmentForm.currency} onChange={(e) => setInvestmentForm({ ...investmentForm, currency: normalizeCurrency(e.target.value) })} />
            <TextField label="Invested" required value={investmentForm.invested} onChange={(e) => setInvestmentForm({ ...investmentForm, invested: e.target.value })} />
            <TextField label="Current value" required value={investmentForm.current} onChange={(e) => setInvestmentForm({ ...investmentForm, current: e.target.value })} />
            <div className="flex items-end"><Button type="submit">Add investment</Button></div>
          </form>
        </Card>

        <Card title="Transfer between accounts" description="Linked two-account move with an optional destination amount for FX.">
          <form className="grid gap-3 sm:grid-cols-3" onSubmit={submitTransfer}>
            <SelectField label="From account" value={transferForm.from_account_id} onChange={(e) => setTransferForm({ ...transferForm, from_account_id: e.target.value })}>
              {accounts.map((account) => <option key={account.id} value={account.id}>{account.name} ({account.currency})</option>)}
            </SelectField>
            <SelectField label="To account" value={transferForm.to_account_id} onChange={(e) => setTransferForm({ ...transferForm, to_account_id: e.target.value })}>
              {accounts.map((account) => <option key={account.id} value={account.id}>{account.name} ({account.currency})</option>)}
            </SelectField>
            <TextField label="Date" type="date" required value={transferForm.date} onChange={(e) => setTransferForm({ ...transferForm, date: e.target.value })} />
            <TextField label="Amount (source)" required value={transferForm.amount} onChange={(e) => setTransferForm({ ...transferForm, amount: e.target.value })} />
            <TextField label="Target amount (optional for FX)" value={transferForm.to_amount} onChange={(e) => setTransferForm({ ...transferForm, to_amount: e.target.value })} />
            <TextField label="Description" value={transferForm.description} onChange={(e) => setTransferForm({ ...transferForm, description: e.target.value })} />
            <div className="sm:col-span-3"><Button type="submit">Create transfer</Button></div>
          </form>
          {transferResult ? <p role="status" className="mt-3 text-xs">Transfer {transferResult.id}: {formatMinor(-transferResult.amount_minor, transferResult.from_currency)} → {formatMinor(transferResult.to_amount_minor, transferResult.to_currency)}</p> : null}
        </Card>
      </div>
    </>
  );
}
