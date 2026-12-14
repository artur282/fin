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

import { api, getAccessToken, getApiBaseUrl, setAccessToken, subscribeSession } from "./api";
import {
  nativeAvailable,
  nativeInit,
  nativeProfile,
  nativeUseServer,
  type NativeProfile,
} from "./native";
import { resetLocalMode, setLocalFallback } from "./offline";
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
  signIn: (user: User) => Promise<void>;
  signOut: () => Promise<void>;
  useOnDevice: () => Promise<void>;
  applyProfile: (profile: NativeProfile) => void;
  completeServerConnect: (user: User, profile: NativeProfile) => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

/** The user a local profile presents: no server account is involved. */
export function localUser(profile: NativeProfile): User {
  return {
    id: profile.profileId,
    email: "On this device",
    base_currency: profile.baseCurrency,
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
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<AuthStatus>("loading");
  const [mode, setMode] = useState<AuthMode>("browser");
  const [user, setUser] = useState<User | null>(null);
  const [profile, setProfile] = useState<NativeProfile | null>(null);
  const [serverSessionExpired, setServerSessionExpired] = useState(false);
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
            }
          : {
              status: "anonymous",
              mode: "browser",
              user: null,
              profile: null,
              fallback: false,
            };
      }
      setLocalFallback(state.fallback);
      setServerSessionExpired(state.fallback);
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
          setUser(localUser(current));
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
    (serverUser: User, next: NativeProfile) => {
      resetLocalMode();
      setLocalFallback(false);
      setServerSessionExpired(false);
      rememberProfile(next);
      setMode("server");
      setUser(serverUser);
      setStatus("authenticated");
      queryClient.clear();
    },
    [queryClient, rememberProfile],
  );

  const signOut = useCallback(async () => {
    if (mode === "local") {
      // Leaving the local profile never deletes local data.
      setLocalFallback(false);
      setServerSessionExpired(false);
      setUser(null);
      setStatus("unconfigured");
      queryClient.clear();
      return;
    }
    if (serverSessionExpired) {
      // There is no server session to end: leave the device copy and show the
      // login page. Nothing local is touched.
      setLocalFallback(false);
      setServerSessionExpired(false);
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
    }
    setLocalFallback(false);
    setServerSessionExpired(false);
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
      signIn,
      signOut,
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
      signIn,
      signOut,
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
        }
      : {
          status: "anonymous",
          mode: "browser",
          user: null,
          profile: null,
          fallback: false,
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
    };
  }
  if (profile?.mode === "server") {
    const restored = await api.restoreSession();
    if (restored) {
      return {
        status: "authenticated",
        mode: "server",
        user: restored,
        profile,
        fallback: false,
      };
    }
    // The session did not survive the restart. The device copy is still a
    // usable ledger, so the shell opens in fallback mode instead of the login
    // page; the profile stays `server` and a later connect resumes sync.
    return {
      status: "authenticated",
      mode: "server",
      user: localUser(profile),
      profile,
      fallback: true,
    };
  }
  return {
    status: "unconfigured",
    mode: "browser",
    user: null,
    profile: null,
    fallback: false,
  };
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