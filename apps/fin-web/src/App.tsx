import { useEffect } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { BrowserRouter, Navigate, Route, Routes, useLocation } from "react-router-dom";

import { ErrorBoundary } from "./components/ErrorBoundary";
import { PublicOnly, RequireAuth } from "./components/Layout";
import { ApiError } from "./lib/api";
import { AuthProvider, useAuth } from "./lib/auth";
import { LocalizeDom, setUILanguage } from "./lib/i18n";
import { preferredLanguageFor } from "./lib/onboarding";
import { AISettingsPage } from "./pages/AISettingsPage";
import { AccountsPage } from "./pages/AccountsPage";
import { AskPage } from "./pages/AskPage";
import { BudgetsPage } from "./pages/BudgetsPage";
import { CategoriesPage } from "./pages/CategoriesPage";
import { ConflictsPage } from "./pages/ConflictsPage";
import { DashboardPage } from "./pages/DashboardPage";
import { ForecastPage } from "./pages/ForecastPage";
import { FrameworkPage } from "./pages/FrameworkPage";
import { ForgotPasswordPage } from "./pages/ForgotPasswordPage";
import { GoalsPage } from "./pages/GoalsPage";
import { ImportsPage } from "./pages/ImportsPage";
import { LoginPage } from "./pages/LoginPage";
import { OnboardingPage } from "./pages/OnboardingPage";
import { PlanPage } from "./pages/PlanPage";
import { ReceiptsPage } from "./pages/ReceiptsPage";
import { RegisterPage } from "./pages/RegisterPage";
import { ReportsPage } from "./pages/ReportsPage";
import { ResetPasswordPage } from "./pages/ResetPasswordPage";
import { SettingsPage } from "./pages/SettingsPage";
import { SubscriptionsPage } from "./pages/SubscriptionsPage";
import { TransactionsPage } from "./pages/TransactionsPage";
import { VerifyEmailPage } from "./pages/VerifyEmailPage";
import { WelcomePage } from "./pages/WelcomePage";

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Finance views share derived totals; always refetch on navigation unless a
      // query opts into a longer staleTime (reference data such as AI status).
      staleTime: 0,
      refetchOnWindowFocus: false,
      retry: (failureCount, error) => {
        if (error instanceof ApiError && error.status < 500) {
          return false;
        }
        return failureCount < 2;
      },
    },
  },
});

const UI_LANGUAGE_STORAGE_KEY = "fin:ui-language";

function storedLanguage(): "en" | "es" {
  try {
    if (typeof localStorage === "undefined") return "en";
    return localStorage.getItem(UI_LANGUAGE_STORAGE_KEY) === "es" ? "es" : "en";
  } catch {
    return "en";
  }
}

function LocalizedRoutes() {
  const { status, mode, user } = useAuth();
  const location = useLocation();
  const authenticatedLanguage =
    status === "authenticated" ? preferredLanguageFor(user, mode) : storedLanguage();
  useEffect(() => {
    if (status !== "authenticated") return;
    try {
      if (typeof localStorage !== "undefined") {
        localStorage.setItem(UI_LANGUAGE_STORAGE_KEY, authenticatedLanguage);
      }
    } catch {
      // Storage can be blocked; the UI still follows the in-memory user preference.
    }
  }, [status, authenticatedLanguage]);
  // The onboarding page owns its bilingual copy and switches immediately when
  // the language control changes, before the user preference is saved.
  const language = location.pathname === "/onboarding" ? "en" : authenticatedLanguage;
  setUILanguage(language);
  return (
    <>
      <LocalizeDom language={language} />
      <ErrorBoundary key={language}>
        <Routes>
          <Route
            path="/login"
            element={
              <PublicOnly>
                <LoginPage />
              </PublicOnly>
            }
          />
          <Route
            path="/register"
            element={
              <PublicOnly>
                <RegisterPage />
              </PublicOnly>
            }
          />
          <Route path="/forgot-password" element={<ForgotPasswordPage />} />
          <Route path="/reset-password" element={<ResetPasswordPage />} />
          <Route path="/verify-email" element={<VerifyEmailPage />} />
          <Route path="/welcome" element={<WelcomePage />} />
          <Route element={<RequireAuth />}>
            <Route path="/onboarding" element={<OnboardingPage />} />
            <Route index element={<AskPage />} />
            <Route path="/dashboard" element={<DashboardPage />} />
            <Route path="/ask" element={<Navigate to="/" replace />} />
            <Route path="/accounts" element={<AccountsPage />} />
            <Route path="/categories" element={<CategoriesPage />} />
            <Route path="/transactions" element={<TransactionsPage />} />
            <Route path="/receipts" element={<ReceiptsPage />} />
            <Route path="/subscriptions" element={<SubscriptionsPage />} />
            <Route path="/budgets" element={<BudgetsPage />} />
            <Route path="/goals" element={<GoalsPage />} />
            <Route path="/plan" element={<PlanPage />} />
            <Route path="/framework" element={<FrameworkPage />} />
            <Route path="/reports" element={<ReportsPage />} />
            <Route path="/forecast" element={<ForecastPage />} />
            <Route path="/imports" element={<ImportsPage />} />
            <Route path="/conflicts" element={<ConflictsPage />} />
            <Route path="/settings/ai" element={<AISettingsPage />} />
            <Route path="/settings" element={<SettingsPage />} />
          </Route>
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </ErrorBoundary>
    </>
  );
}

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <AuthProvider>
          <LocalizedRoutes />
        </AuthProvider>
      </BrowserRouter>
    </QueryClientProvider>
  );
}
