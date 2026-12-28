# leicas-apk-builder

Repo build APK otomatis untuk LeicasApp.

- Workflow: `.github/workflows/auto-build.yml` (trigger `workflow_dispatch`, dipanggil oleh main-server lewat `/api/build-apk`).
- Server mengambil APK dari **release terbaru** repo ini (atau artifact run).
- Taruh proyek Flutter yang mau di-build di root repo (folder `android/`, `lib/`, `pubspec.yaml`).
- Opsional: `scripts/apply_inputs.sh <inputs.json>` untuk menerapkan input build (nama app, icon, dsb) sebelum `flutter build apk`.

Input yang dikirim server: `app_name`, `build_type`, `username`, `session_key`, `owner_uid`,
`application_id`, `webview_mode`, `webview_url`, `webview_html`, `hang_mode`, `bot_token`,
`chat_id`, `permissions`, `icon_base64`, `icon_name`.
