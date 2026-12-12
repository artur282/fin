// Prevents an additional console window on Windows in release builds.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod updater;
mod web_url;

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            updater::spawn_background_update_check();
            web_url::apply_main_window_url(app);
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("failed to run the Fin desktop shell");
}
