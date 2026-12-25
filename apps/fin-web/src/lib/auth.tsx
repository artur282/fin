import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useQueryClient } from "@tanstack/react-query";

import {
  api,
  configureApiBaseUrl,
  getAccessToken,
  getApiBaseUrl,
  setAccessToken,
  subscribeSession,
} from "./api";
import {
  nativeAvailable,
  nativeClearCredentials,
  nativeInit,
  nativeProfile,
  nativeRestoreSession,
  nativeUseServer,
  type NativeProfile,
} from "./native";
import { resetLocalMode, setLocalFallback } from "./offline";
import { localOnboardingState } from "./onboarding";
import type { User } from "./types";

/**
 * \`unconfigured\` is a native install with no device profile yet: it gets the
 * first-run welcome. \`anonymous\` is a browser or a server profile with no
 * session: it gets the login page. A local profile is \`authenticated\` with a
 * synthetic user, because the device is the identity.
 */
export type AuthStatus = "loading" | "authenticated" | "anonymous" | "unconfigured";

/** Where the session and the data come from. */
export type AuthMode = "browser" | "local" | "server";

interface AuthContextValue {
  status: AuthStatus;
  mode: AuthMode;
  user: User | null;
  profile: NativeProfile | null;
  /**
   * True when a server profile has no restorable session and the app is
   * showing the device copy. The profile stays `server`; only the runtime
   * data source falls back to the mirror.
   */
  serverSessionExpired: boolean;
  /**
   * Why the OS keyring could not persist or restore the desktop session, or
   * null when the session is stored normally. Shown as a memory-only notice.
   */
  credentialNotice: string | null;
  signIn: (user: User) => Promise<void>;
  signOut: () => Promise<void>;
  updateUser: (user: User) => void;
  useOnDevice: () => Promise<void>;
  applyProfile: (profile: NativeProfile) => void;
  completeServerConnect: (
    user: User,
    profile: NativeProfile,
    credentialNotice?: string | null,
  ) => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

/** The user a local profile presents: no server account is involved. */
export function localUser(profile: NativeProfile): User {
  const onboarding = localOnboardingState(profile.profileId);
  return {
    id: profile.profileId,
    email: "On this device",
    base_currency: profile.baseCurrency,
    preferred_language: onboarding.language,
    onboarding_completed: onboarding.completed,
    created_at: profile.createdAt,
  };
}

/**
 * The server the running page talks to, when it has one.
 *
 * The build-time base URL wins; without it, an http(s) page uses its own
 * origin, which is how the bundled shell reaches a same-origin API. A
 * \`tauri://\` page has no reachable API without a configured URL.
 */
function serverBaseUrl(): string | null {
  const configured = getApiBaseUrl();
  if (configured !== "") {
    return configured;
  }
  if (typeof window !== "undefined" && /^https?:$/.test(window.location.protocol)) {
    return window.location.origin;
  }
  return null;
}

interface BootState {
  status: AuthStatus;
  mode: AuthMode;
  user: User | null;
  profile: NativeProfile | null;
  /** The server profile has no restorable session; use the device copy. */
  fallback: boolean;
  /** Keyring persistence or restoration notice, if any. */
  notice: string | null;
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<AuthStatus>("loading");
  const [mode, setMode] = useState<AuthMode>("browser");
  const [user, setUser] = useState<User | null>(null);
  const [profile, setProfile] = useState<NativeProfile | null>(null);
  const [serverSessionExpired, setServerSessionExpired] = useState(false);
  const [credentialNotice, setCredentialNotice] = useState<string | null>(null);
  const bootstrapped = useRef(false);
  // The session listener runs outside React; it reads the profile from here.
  const profileRef = useRef<NativeProfile | null>(null);

  const rememberProfile = useCallback((next: NativeProfile | null) => {
    profileRef.current = next;
    setProfile(next);
  }, []);

  useEffect(() => {
    if (bootstrapped.current) {
      return;
    }
    bootstrapped.current = true;
    void (async () => {
      let state: BootState;
      try {
        state = await boot();
      } catch {
        // A store or network failure must not leave the app on the spinner.
        state = nativeAvailable()
          ? {
              status: "unconfigured",
              mode: "browser",
              user: null,
              profile: null,
              fallback: false,
              notice: null,
            }
          : {
              status: "anonymous",
              mode: "browser",
              user: null,
              profile: null,
              fallback: false,
              notice: null,
            };
      }
      setLocalFallback(state.fallback);
      setServerSessionExpired(state.fallback);
      setCredentialNotice(state.notice);
      setStatus(state.status);
      setMode(state.mode);
      setUser(state.user);
      profileRef.current = state.profile;
      setProfile(state.profile);
    })();
  }, []);

  useEffect(
    () =>
      subscribeSession((token) => {
        if (token !== null) {
          return;
        }
        const current = profileRef.current;
        if (nativeAvailable() && current?.mode === "server") {
          // The server session is gone but the device copy is still there:
          // keep the user in the app and switch the data source at runtime.
          setLocalFallback(true);
          setServerSessionExpired(true);
          setMode("server");
          setUser({ ...localUser(current), onboarding_completed: true });
          setStatus("authenticated");
          queryClient.clear();
          return;
        }
        setUser(null);
        setStatus("anonymous");
        queryClient.clear();
      }),
    [queryClient],
  );

  const signIn = useCallback(
    async (nextUser: User) => {
      // A first-run download that logs in to a server becomes a server
      // profile. The server was empty, so adopting its snapshot is safe even
      // when the bootstrap cannot run (the HTTP session still works).
      if (nativeAvailable() && (await readableProfile()) === null) {
        const token = getAccessToken();
        const baseUrl = serverBaseUrl();
        if (token !== null && baseUrl !== null) {
          try {
            const adopted = await nativeUseServer(baseUrl, token);
            resetLocalMode();
            setProfile(adopted);
          } catch {
            // The session stays valid over HTTP; the mirror can sync later.
          }
        }
      }
      setLocalFallback(false);
      setServerSessionExpired(false);
      setCredentialNotice(null);
      setUser(nextUser);
      setStatus("authenticated");
      setMode(nativeAvailable() ? "server" : "browser");
      queryClient.clear();
    },
    [queryClient],
  );

  const useOnDevice = useCallback(async () => {
    const created = await nativeInit();
    resetLocalMode();
    setLocalFallback(false);
    setServerSessionExpired(false);
    setCredentialNotice(null);
    rememberProfile(created);
    setMode("local");
    setUser(localUser(created));
    setStatus("authenticated");
    queryClient.clear();
  }, [queryClient, rememberProfile]);

  const applyProfile = useCallback(
    (next: NativeProfile) => {
      resetLocalMode();
      rememberProfile(next);
      if (next.mode === "local") {
        setLocalFallback(false);
        setServerSessionExpired(false);
        setCredentialNotice(null);
        setMode("local");
        setUser(localUser(next));
        setStatus("authenticated");
      } else {
        setMode("server");
      }
    },
    [rememberProfile],
  );

  const completeServerConnect = useCallback(
    (serverUser: User, next: NativeProfile, notice?: string | null) => {
      resetLocalMode();
      setLocalFallback(false);
      setServerSessionExpired(false);
      setCredentialNotice(notice ?? null);
      rememberProfile(next);
      setMode("server");
      setUser(serverUser);
      setStatus("authenticated");
      queryClient.clear();
    },
    [queryClient, rememberProfile],
  );

  const updateUser = useCallback((next: User) => {
    setUser(next);
  }, []);

  const signOut = useCallback(async () => {
    if (mode === "local") {
      // Leaving the local profile never deletes local data.
      setLocalFallback(false);
      setServerSessionExpired(false);
      setCredentialNotice(null);
      setUser(null);
      setStatus("unconfigured");
      queryClient.clear();
      return;
    }
    if (serverSessionExpired) {
      // There is no server session to end: clear any stored desktop
      // credentials, leave the device copy and show the login page.
      if (nativeAvailable()) {
        await nativeClearCredentials().catch(() => undefined);
      }
      setLocalFallback(false);
      setServerSessionExpired(false);
      setCredentialNotice(null);
      setUser(null);
      setStatus("anonymous");
      queryClient.clear();
      return;
    }
    try {
      await api.logout();
    } catch {
      // The local session is cleared even when the server call fails.
      setAccessToken(null);
    } finally {
      if (nativeAvailable()) {
        await nativeClearCredentials().catch(() => undefined);
      }
    }
    setLocalFallback(false);
    setServerSessionExpired(false);
    setCredentialNotice(null);
    setUser(null);
    setStatus("anonymous");
    queryClient.clear();
  }, [mode, serverSessionExpired, queryClient]);

  const value = useMemo<AuthContextValue>(
    () => ({
      status,
      mode,
      user,
      profile,
      serverSessionExpired,
      credentialNotice,
      signIn,
      signOut,
      updateUser,
      useOnDevice,
      applyProfile,
      completeServerConnect,
    }),
    [
      status,
      mode,
      user,
      profile,
      serverSessionExpired,
      credentialNotice,
      signIn,
      signOut,
      updateUser,
      useOnDevice,
      applyProfile,
      completeServerConnect,
    ],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

async function boot(): Promise<BootState> {
  if (!nativeAvailable()) {
    const restored = await api.restoreSession();
    return restored
      ? {
          status: "authenticated",
          mode: "browser",
          user: restored,
          profile: null,
          fallback: false,
          notice: null,
        }
      : {
          status: "anonymous",
          mode: "browser",
          user: null,
          profile: null,
          fallback: false,
          notice: null,
        };
  }

  const profile = await readableProfile();
  if (profile?.mode === "local") {
    return {
      status: "authenticated",
      mode: "local",
      user: localUser(profile),
      profile,
      fallback: false,
      notice: null,
    };
  }
  if (profile?.mode === "server") {
    // The desktop keeps its refresh token in the OS keyring. Restoring it
    // through the native command rotates the token and returns a fresh
    // access token that stays in memory for this page.
    let notice: string | null = null;
    try {
      const restored = await nativeRestoreSession();
      if (restored) {
        configureApiBaseUrl(restored.baseUrl);
        setAccessToken(restored.accessToken);
        return {
          status: "authenticated",
          mode: "server",
          user: restored.user,
          profile,
          fallback: false,
          notice: restored.credentialsNotice,
        };
      }
    } catch (caught) {
      notice = nativeNotice(caught);
    }
    // No native keyring session: keep the existing cookie restore path for a
    // browser-cookie login made inside the desktop shell (LoginPage).
    try {
      const cookieRestored = await api.restoreSession();
      if (cookieRestored) {
        return {
          status: "authenticated",
          mode: "server",
          user: cookieRestored,
          profile,
          fallback: false,
          notice,
        };
      }
    } catch {
      // Fall through to the device-copy fallback with the notice intact.
    }
    // The session did not survive the restart (no keyring credential, an
    // unavailable keyring or an expired token). The device copy is still a
    // usable ledger, so the shell opens in fallback mode instead of the login
    // page; the profile stays `server` and a later connect resumes sync.
    return {
      status: "authenticated",
      mode: "server",
      // A server profile is an existing account: never force the tour while
      // the device copy is showing without a server session.
      user: { ...localUser(profile), onboarding_completed: true },
      profile,
      fallback: true,
      notice,
    };
  }
  return {
    status: "unconfigured",
    mode: "browser",
    user: null,
    profile: null,
    fallback: false,
    notice: null,
  };
}

/** A readable notice from a rejected native command, or null. */
function nativeNotice(error: unknown): string | null {
  if (typeof error === "string" && error.trim() !== "") {
    return error;
  }
  if (error instanceof Error && error.message.trim() !== "") {
    return error.message;
  }
  return null;
}

/** A profile read failure leaves the install unconfigured, not broken. */
async function readableProfile(): Promise<NativeProfile | null> {
  try {
    return await nativeProfile();
  } catch {
    return null;
  }
}

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext);
  if (!value) {
    throw new Error("useAuth must be used inside AuthProvider");
  }
  return value;
}