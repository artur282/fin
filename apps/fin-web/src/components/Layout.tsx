import { useEffect, useRef, useState, type ReactNode } from "react";
import { Link, NavLink, Navigate, Outlet, useLocation } from "react-router-dom";

import { useAuth, type AuthMode } from "../lib/auth";
import { nativeAvailable } from "../lib/native";
import { needsOnboarding } from "../lib/onboarding";
import { SyncBar } from "./SyncBar";
import { UpdateBanner } from "./UpdateBanner";
import { Spinner } from "./ui";

interface NavItem {
  to: string;
  label: string;
  end: boolean;
  /** Router-only pages only a desktop server profile can render. */
  serverOnly?: boolean;
}

const NAV_ITEMS: NavItem[] = [
  { to: "/", label: "Ask", end: true },
  { to: "/dashboard", label: "Dashboard", end: false },
  { to: "/accounts", label: "Accounts", end: false },
  { to: "/categories", label: "Categories", end: false },
  { to: "/transactions", label: "Transactions", end: false },
  { to: "/receipts", label: "Receipts", end: false },
  { to: "/subscriptions", label: "Subscriptions", end: false },
  { to: "/budgets", label: "Budgets", end: false },
  { to: "/goals", label: "Goals", end: false },
  { to: "/reports", label: "Reports", end: false },
  { to: "/forecast", label: "Forecast", end: false },
  { to: "/plan", label: "Plan", end: false },
  { to: "/framework", label: "Framework", end: false },
  { to: "/imports", label: "Imports", end: false },
  { to: "/conflicts", label: "Conflicts", end: false, serverOnly: true },
  { to: "/settings", label: "Settings", end: false },
];

/** Conflicts only exist for a desktop server profile. */
function visibleNavItems(mode: AuthMode): NavItem[] {
  return NAV_ITEMS.filter(
    (item) => !item.serverOnly || (nativeAvailable() && mode === "server"),
  );
}

const PRIMARY_MOBILE = new Set(["/", "/dashboard", "/transactions", "/budgets", "/reports"]);
const MOBILE_LABELS: Record<string, string> = {
  "/": "Ask",
  "/dashboard": "Home",
  "/transactions": "Moves",
  "/budgets": "Budgets",
  "/reports": "Reports",
};

function desktopNavClass(isActive: boolean): string {
  return [
    "flex items-center justify-between px-3 py-2 text-[12px] font-semibold transition pointer-coarse:min-h-11",
    isActive
      ? "bg-[#c7261b] text-white"
      : "text-white/65 hover:bg-white/10 hover:text-white",
  ].join(" ");
}

function mobileNavClass(isActive: boolean): string {
  return [
    "flex flex-col items-center justify-center gap-1 py-2.5 text-[10px] font-bold uppercase tracking-[0.06em]",
    isActive ? "text-[#c7261b]" : "text-[#5f5f5f]",
  ].join(" ");
}

function LoadingScreen() {
  return (
    <div className="flex min-h-screen items-center justify-center bg-white px-4">
      <div className="text-center">
        <p className="text-3xl font-black tracking-[-0.05em] text-[#111]">
          Fin<span className="text-[#e23b2e]">.</span>
        </p>
        <div className="mt-4 flex justify-center">
          <Spinner label="Checking your session" />
        </div>
      </div>
    </div>
  );
}

export function PublicOnly({ children }: { children: ReactNode }) {
  const { status } = useAuth();

  if (status === "loading") {
    return <LoadingScreen />;
  }
  if (status === "authenticated") {
    return <Navigate to="/" replace />;
  }
  return <>{children}</>;
}

export function RequireAuth() {
  const { status, mode, user } = useAuth();
  const location = useLocation();

  if (status === "loading") {
    return <LoadingScreen />;
  }
  if (status === "unconfigured") {
    return <Navigate to="/welcome" replace />;
  }
  if (status === "anonymous") {
    return (
      <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />
    );
  }
  if (
    needsOnboarding(user, mode) &&
    location.pathname !== "/onboarding"
  ) {
    return <Navigate to="/onboarding" replace />;
  }
  if (location.pathname === "/onboarding") {
    return <Outlet />;
  }
  return <AppShell />;
}

export function AppShell() {
  const { user, mode, signOut } = useAuth();
  const location = useLocation();
  const [menuOpen, setMenuOpen] = useState(false);
  const menuButtonRef = useRef<HTMLButtonElement>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const navItems = visibleNavItems(mode);

  const restoreFocusRef = useRef(false);

  function closeMenu(restoreFocus = true) {
    restoreFocusRef.current = restoreFocus;
    setMenuOpen(false);
  }

  useEffect(() => {
    setMenuOpen(false);
  }, [location.pathname]);

  useEffect(() => {
    if (menuOpen) {
      closeButtonRef.current?.focus();
      return;
    }
    if (restoreFocusRef.current) {
      restoreFocusRef.current = false;
      menuButtonRef.current?.focus();
    }
  }, [menuOpen]);

  useEffect(() => {
    if (!menuOpen) {
      return undefined;
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        closeMenu();
        return;
      }
      if (event.key !== "Tab") {
        return;
      }
      const dialog = dialogRef.current;
      if (!dialog) {
        return;
      }
      const focusable = [...dialog.querySelectorAll<HTMLElement>(
        'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
      )].filter((element) => element.getClientRects().length > 0);
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (!first || !last) {
        return;
      }
      const active = document.activeElement;
      if (event.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          event.preventDefault();
          last.focus();
        }
      } else if (active === last || !dialog.contains(active)) {
        event.preventDefault();
        first.focus();
      }
    }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [menuOpen]);

  const current =
    NAV_ITEMS.find((item) => item.to === location.pathname)?.label ??
    (location.pathname.startsWith("/settings/ai") ? "AI settings" : "Settings");
  const initial = (user?.email?.[0] ?? "F").toUpperCase();

  return (
    <>
      <div className="flex min-h-screen bg-white" inert={menuOpen || undefined}>
        <a
          href="#main"
          className="sr-only focus:not-sr-only focus:absolute focus:left-4 focus:top-4 focus:z-50 focus:border-2 focus:border-[#111] focus:bg-white focus:px-3 focus:py-2 focus:text-[10px] focus:font-bold focus:uppercase focus:tracking-[0.12em] focus:text-[#111]"
        >
          Skip to content
        </a>

        <aside className="hidden w-60 shrink-0 flex-col border-r-2 border-[#111] bg-[#111] px-4 py-5 text-white md:flex">
          <Link to="/" className="text-2xl font-black tracking-[-0.05em] text-white">
            Fin<span className="text-[#e23b2e]">.</span>
          </Link>
          <p className="mt-1 text-[10px] font-bold uppercase tracking-[0.2em] text-white/60">
            Personal ledger
          </p>
          <nav aria-label="Main" className="mt-6 flex flex-1 flex-col gap-0.5">
            {navItems.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
                end={item.end}
                className={({ isActive }) => desktopNavClass(isActive)}
              >
                {item.label}
              </NavLink>
            ))}
          </nav>
          <div className="border-t border-white/15 pt-4">
            <p className="truncate text-[10px] text-white/60">{user?.email}</p>
            <button
              type="button"
              onClick={() => void signOut()}
              className="mt-2 w-full border-2 border-white/30 px-3 py-2 text-[10px] font-bold uppercase tracking-[0.12em] text-white transition hover:border-white hover:bg-white hover:text-[#111]"
            >
              Sign out
            </button>
          </div>
        </aside>

        <div className="flex min-w-0 flex-1 flex-col">
          <header className="sticky top-0 z-30 flex items-center justify-between gap-3 border-b-2 border-[#111] bg-white px-4 py-3 md:px-6">
            <div className="flex min-w-0 items-center gap-3">
              <button
                ref={menuButtonRef}
                type="button"
                onClick={() => setMenuOpen(true)}
                aria-label="Open menu"
                aria-expanded={menuOpen}
                aria-controls="mobile-menu"
                className="flex h-11 w-11 flex-col items-center justify-center gap-1 border-2 border-[#111] md:hidden"
              >
                <span aria-hidden="true" className="h-0.5 w-4 bg-[#111]" />
                <span aria-hidden="true" className="h-0.5 w-4 bg-[#111]" />
                <span aria-hidden="true" className="h-0.5 w-4 bg-[#111]" />
              </button>
              <Link to="/" className="inline-flex min-h-11 min-w-11 items-center justify-center text-2xl font-black tracking-[-0.05em] text-[#111] md:hidden">
                Fin<span className="text-[#e23b2e]">.</span>
              </Link>
              <p className="truncate text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                Personal <span className="mx-2 text-[#c7261b]">/</span>{" "}
                <span className="text-[#111]">{current}</span>
              </p>
            </div>
            <div className="flex items-center gap-3">
              <span className="hidden max-w-[16rem] truncate text-[10px] font-medium text-[#5f5f5f] sm:block">
                {user?.email}
              </span>
              <span
                aria-hidden="true"
                className="flex h-8 w-8 items-center justify-center border-2 border-[#111] bg-[#111] text-[10px] font-bold uppercase text-white"
              >
                {initial}
              </span>
            </div>
          </header>

          {mode !== "local" ? <SyncBar /> : null}
          <UpdateBanner />

          <main
            id="main"
            className="mx-auto w-full max-w-7xl flex-1 px-4 py-6 pb-24 md:px-6 md:py-8 md:pb-8"
          >
            <Outlet />
          </main>
        </div>
      </div>

      <nav
        aria-label="Primary mobile"
        inert={menuOpen || undefined}
        className="fixed inset-x-0 bottom-0 z-30 grid grid-cols-5 border-t-2 border-[#111] bg-white md:hidden"
      >
        {navItems.filter((item) => PRIMARY_MOBILE.has(item.to)).map((item) => (
          <NavLink
            key={item.to}
            to={item.to}
            end={item.end}
            className={({ isActive }) => mobileNavClass(isActive)}
          >
            {({ isActive }) => (
              <>
                <span
                  aria-hidden="true"
                  className={["h-1.5 w-1.5", isActive ? "bg-[#e23b2e]" : "bg-[#111]"].join(" ")}
                />
                {MOBILE_LABELS[item.to] ?? item.label}
              </>
            )}
          </NavLink>
        ))}
      </nav>

      {menuOpen ? (
        <div
          ref={dialogRef}
          id="mobile-menu"
          role="dialog"
          aria-modal="true"
          aria-label="Menu"
          className="fixed inset-0 z-50 flex flex-col bg-[#111] p-5 text-white md:hidden"
        >
          <div className="flex items-center justify-between">
            <span className="text-2xl font-black tracking-[-0.05em]">
              Fin<span className="text-[#e23b2e]">.</span>
            </span>
            <button
              ref={closeButtonRef}
              type="button"
              onClick={() => closeMenu()}
              className="border-2 border-white/30 px-3 py-2 text-[10px] font-bold uppercase tracking-[0.12em] text-white transition hover:border-white hover:bg-white hover:text-[#111]"
            >
              Close
            </button>
          </div>
          <nav aria-label="Mobile main" className="mt-6 flex-1 overflow-y-auto">
            {navItems.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
                end={item.end}
                onClick={() => setMenuOpen(false)}
                className={({ isActive }) =>
                  [
                    "block border-b border-white/10 py-3 text-sm font-semibold transition",
                    isActive
                      ? "-mx-3 bg-[#c7261b] px-3 text-white"
                      : "text-white/75 hover:text-white",
                  ].join(" ")
                }
              >
                {item.label}
              </NavLink>
            ))}
          </nav>
          <button
            type="button"
            onClick={() => void signOut()}
            className="mt-4 w-full border-2 border-white/30 px-3 py-3 text-[10px] font-bold uppercase tracking-[0.12em] text-white transition hover:border-white hover:bg-white hover:text-[#111]"
          >
            Sign out
          </button>
        </div>
      ) : null}
    </>
  );
}
