// Prevents an additional console window on Windows in release builds.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod commands;
mod updater;
mod web_url;

use tauri::Manager;

use crate::commands::LocalState;
use fin_desktop_local::LocalStore;

#[tauri::command]
fn update_ready_version() -> Option<String> {
    updater::ready_version()
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![
            commands::local_status,
            commands::local_list,
            commands::local_get,
            commands::local_conflicts,
            commands::local_resolve_conflict,
            commands::local_create,
            commands::local_update,
            commands::local_delete,
            commands::local_sync,
            commands::local_profile,
            commands::local_init,
            commands::local_set_base_currency,
            commands::local_login,
            commands::local_server_empty,
            commands::local_upload,
            commands::local_use_server,
            commands::local_export_backup,
            commands::local_backup_preview,
            commands::local_restore_backup,
            commands::local_restore_session,
            commands::local_refresh_session,
            commands::local_clear_credentials,
            commands::local_ai_save_secret,
            commands::local_ai_delete_secret,
            commands::local_ai_chat,
            commands::local_ai_probe,
            update_ready_version,
        ])
        .setup(|app| {
            app.manage(open_local_state(app.handle()));
            updater::spawn_background_update_check();
            web_url::apply_main_window_url(app);
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("failed to run the Fin desktop shell");
}

/// Opens the local store under the app data directory.
///
/// A store that cannot open is reported on stderr and leaves the managed state
/// unavailable: the window still starts and every command answers with a typed
/// error instead of the shell panicking on a missing database.
fn open_local_state(app: &tauri::AppHandle) -> LocalState {
    match app.path().app_data_dir() {
        Ok(directory) => open_local_state_in(&directory),
        Err(error) => {
            eprintln!(
                "[local] cannot resolve the app data directory: {error}; the local store is unavailable"
            );
            LocalState::unavailable()
        }
    }
}

/// Opens the store in `directory`, creating the directory when it is missing.
fn open_local_state_in(directory: &std::path::Path) -> LocalState {
    if let Err(error) = std::fs::create_dir_all(directory) {
        eprintln!(
            "[local] cannot create {}: {error}; the local store is unavailable",
            directory.display()
        );
        return LocalState::unavailable();
    }
    let path = directory.join("fin.db");
    match LocalStore::open(&path) {
        Ok(store) => {
            eprintln!("[local] local store ready at {}", path.display());
            LocalState::new(store)
        }
        Err(error) => {
            eprintln!(
                "[local] cannot open {}: {error}; the local store is unavailable",
                path.display()
            );
            LocalState::unavailable()
        }
    }
}

#[cfg(test)]
mod tests {
    use std::fs;
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::sync::Once;

    use super::*;
    use crate::commands::CommandError;

    static NEXT: AtomicU64 = AtomicU64::new(0);

    fn ensure_test_database_key() {
        static INIT: Once = Once::new();
        INIT.call_once(|| {
            std::env::set_var(
                fin_desktop_local::DB_KEY_ENV,
                "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            );
        });
    }

    /// A temporary directory that removes itself, even when a test panics.
    struct ScratchDir {
        path: PathBuf,
    }

    impl ScratchDir {
        fn new(label: &str) -> Self {
            ensure_test_database_key();
            let path = std::env::temp_dir().join(format!(
                "fin-desktop-open-{}-{label}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir_all(&path).expect("the scratch directory must be creatable");
            Self { path }
        }

        fn path(&self) -> &Path {
            &self.path
        }
    }

    impl Drop for ScratchDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    #[test]
    fn the_webview_gets_the_tauri_global_api() {
        let context: tauri::Context<tauri::Wry> = tauri::generate_context!();
        assert!(
            context.config().app.with_global_tauri,
            "withGlobalTauri must stay enabled so the same-origin web build can call the commands"
        );
    }

    #[test]
    fn a_store_in_a_fresh_directory_opens_and_reports_status() {
        let directory = ScratchDir::new("fresh");

        let state = open_local_state_in(directory.path());
        let status = state.status().expect("the store must open");
        assert_eq!(status.last_seq, 0);
        assert_eq!(status.pending, 0);
        assert!(!status.bootstrap_done);
    }

    #[test]
    fn a_store_that_cannot_open_leaves_the_window_with_typed_errors() {
        let directory = ScratchDir::new("garbage");
        fs::write(directory.path().join("fin.db"), b"not a sqlite database")
            .expect("the broken fixture must be writable");

        let state = open_local_state_in(directory.path());
        assert_eq!(state.status(), Err(CommandError::Unavailable));
        assert_eq!(
            state.list("account"),
            Err(CommandError::Unavailable),
            "the window must start with commands that answer instead of panicking"
        );
    }
}
