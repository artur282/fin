import { useEffect, useState } from "react";

import { t } from "../lib/i18n";
import { nativeAvailable, nativeUpdateReadyVersion } from "../lib/native";
import { checkLatestRelease, desktopReadyVersion, type AvailableUpdate } from "../lib/update";

const DISMISSED_WEB_KEY = "fin.update.dismissed.web";
const DISMISSED_DESKTOP_KEY = "fin.update.dismissed.desktop";
const DESKTOP_POLL_MS = 30_000;

function readDismissedVersion(key: string): string | null {
  try {
    return window.sessionStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeDismissedVersion(key: string, version: string): void {
  try {
    window.sessionStorage.setItem(key, version);
  } catch {
    // Ignore storage errors; the banner is still dismissed for this mount.
  }
}

/**
 * Shows a dismissible notice when a newer web build is published on GitHub
 * releases, or when the desktop shell already installed an update that needs
 * a restart. It never blocks the UI and never throws on failed checks.
 */
export function UpdateBanner() {
  const [webUpdate, setWebUpdate] = useState<AvailableUpdate | null>(null);
  const [desktopReady, setDesktopReady] = useState<string | null>(null);
  const [dismissedWeb, setDismissedWeb] = useState<string | null>(() =>
    readDismissedVersion(DISMISSED_WEB_KEY),
  );
  const [dismissedDesktop, setDismissedDesktop] = useState<string | null>(() =>
    readDismissedVersion(DISMISSED_DESKTOP_KEY),
  );

  useEffect(() => {
    let active = true;
    void checkLatestRelease().then((update) => {
      if (active && update !== null) {
        setWebUpdate(update);
      }
    });
    if (!nativeAvailable()) {
      return () => {
        active = false;
      };
    }
    const refreshDesktop = () => {
      void desktopReadyVersion(nativeUpdateReadyVersion).then((version) => {
        if (active && version !== null) {
          setDesktopReady(version);
        }
      });
    };
    refreshDesktop();
    const timer = window.setInterval(refreshDesktop, DESKTOP_POLL_MS);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, []);

  if (desktopReady !== null && dismissedDesktop !== desktopReady) {
    return (
      <div
        role="status"
        className="mx-4 mt-3 flex flex-wrap items-center justify-between gap-3 border-2 border-[#111] bg-white px-4 py-3 md:mx-6"
      >
        <p className="text-sm text-[#111]">
          {t(`Version ${desktopReady} installed. Restart Fin to use it.`)}
        </p>
        <button
          type="button"
          className="border-2 border-[#111] px-3 py-1.5 text-[10px] font-bold uppercase tracking-[0.06em] text-[#111] hover:bg-[#111] hover:text-white"
          onClick={() => {
            setDismissedDesktop(desktopReady);
            writeDismissedVersion(DISMISSED_DESKTOP_KEY, desktopReady);
          }}
        >
          {t("Dismiss")}
        </button>
      </div>
    );
  }

  if (webUpdate !== null && dismissedWeb !== webUpdate.version) {
    return (
      <div
        role="status"
        className="mx-4 mt-3 flex flex-wrap items-center justify-between gap-3 border-2 border-[#111] bg-white px-4 py-3 md:mx-6"
      >
        <p className="text-sm text-[#111]">
          {t(`New version v${webUpdate.version} available.`)}{" "}
          <a
            className="font-semibold underline"
            href={webUpdate.url}
            target="_blank"
            rel="noreferrer"
          >
            {t("Release notes")}
          </a>
        </p>
        <div className="flex gap-2">
          <button
            type="button"
            className="border-2 border-[#111] bg-[#e23b2e] px-3 py-1.5 text-[10px] font-bold uppercase tracking-[0.06em] text-white hover:bg-[#c7261b]"
            onClick={() => window.location.reload()}
          >
            {t("Reload")}
          </button>
          <button
            type="button"
            className="border-2 border-[#111] px-3 py-1.5 text-[10px] font-bold uppercase tracking-[0.06em] text-[#111] hover:bg-[#111] hover:text-white"
            onClick={() => {
              setDismissedWeb(webUpdate.version);
              writeDismissedVersion(DISMISSED_WEB_KEY, webUpdate.version);
            }}
          >
            {t("Dismiss")}
          </button>
        </div>
      </div>
    );
  }

  return null;
}
