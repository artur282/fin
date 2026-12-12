// Prevents an additional console window on Windows in release builds.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod updater;

fn main() {
    tauri::Builder::default()
        .setup(|_app| {
            updater::spawn_background_update_check();
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("failed to run the Fin desktop shell");
}
