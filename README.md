# DroidForge IDE

Ứng dụng **Android IDE native** (viết bằng **Kotlin + Material 3 + Sora Editor**) cho phép lập trình, thiết kế giao diện XML, xem trước WebView, ký Keystore và **xuất APK trực tiếp** bằng cả hai chế độ:

- **Offline Build (trên thiết bị Android):** Pipeline 7 bước thực thụ (`aapt2 compile` → `aapt2 link` → **ECJ** biên dịch Java tích hợp sẵn → `D8` → đóng gói APK giữ `resources.arsc` không nén → **APKSigner** ký v1/v2/v3).
- **Cloud Build (GitHub Actions):** Tự động đẩy mã nguồn lên repository GitHub qua REST Git Data API, kích hoạt workflow Gradle, theo dõi tiến trình build, tải APK artifact về máy (hỗ trợ đầy đủ **Kotlin**, **Jetpack Compose**, thư viện Gradle & bản **Release**).

## Tính năng chính

- **4 mẫu dự án có sẵn:**
  - `Java + XML (Android Views)` — Offline & Cloud
  - `HTML / CSS / JS → WebView APK` — Offline & Cloud (có `Android.showToast` JS bridge)
  - `Kotlin + Jetpack Compose` — Cloud Gradle
  - `Kotlin + XML (Material 3)` — Cloud Gradle
- **Trình soạn thảo code (Sora Editor):** Giao diện Dark Modern, highlight cú pháp Java / Kotlin / XML / HTML / CSS / JS / JSON / Gradle / YAML, nhiều tab, thanh ký tự nhanh phía trên bàn phím, undo/redo, cây thư mục CRUD.
- **Visual Layout Editor:** Kéo/thêm widget Android vào canvas xem trước điện thoại, chọn & chỉnh thuộc tính, sắp xếp thứ tự, đồng bộ 2 chiều với mã XML.
- **WebView Live Preview:** Chạy thử trực tiếp dự án HTML/CSS/JS kèm bảng Console JS & native bridge.
- **Quản lý Keystore & Ký APK:** Tích hợp sẵn Debug Keystore, tạo Release Keystore PKCS12 / RSA-2048 bằng BouncyCastle, nhập `.jks`/`.p12`/`.keystore`, kiểm tra chứng chỉ APK (v1/v2/v3, SHA-1/SHA-256).
- **Build Log & Cài đặt APK trực tiếp:** Log màu theo cấp độ, lỗi biên dịch ECJ bấm vào nhảy thẳng tới dòng code, danh sách APK đầu ra hỗ trợ **Cài đặt / Chia sẻ / Kiểm tra chữ ký**.

## Cấu trúc dự án

```
app/src/main/java/com/droidforge/ide/
├── DroidForgeApp.kt               # Khởi tạo thư mục & BouncyCastle provider
├── model/IdeModels.kt             # Model project, tab, build log, keystore, cloud config
├── data/
│   ├── PreferencesManager.kt      # Cấu hình editor, cloud GitHub, URL toolchain
│   ├── ProjectRepository.kt       # CRUD project, file tree, nhập ZIP
│   └── KeystoreManager.kt         # Tạo/nạp/xác thực PKCS12/JKS keystore
├── templates/ProjectTemplates.kt  # Mẫu dự án Java, Kotlin, Compose, WebView
├── build/
│   ├── offline/
│   │   ├── ToolchainManager.kt    # Kiểm tra, tải về hoặc nhập android.jar, aapt2, d8.jar
│   │   ├── ApkSignerHelper.kt     # Ký & xác minh APK v1+v2+v3 (apksig)
│   │   └── OfflineBuildEngine.kt  # Pipeline 7 bước build APK offline
│   └── cloud/
│       └── CloudBuildEngine.kt    # Đồng bộ & build Gradle qua GitHub Actions API
├── editor/
│   ├── IdeDarkColorScheme.kt      # Theme GitHub Dark / VS Code Dark Modern
│   └── MultiLangSyntax.kt         # Highlight cú pháp đa ngôn ngữ
├── ui/
│   ├── MainActivity.kt            # Trang chủ & quản lý dự án
│   ├── EditorActivity.kt          # Không gian IDE chính
│   ├── LayoutEditorActivity.kt    # Thiết kế giao diện XML 2 chiều
│   ├── WebPreviewActivity.kt      # Xem trước WebView APK + Console
│   ├── KeystoreActivity.kt        # Quản lý Keystore & chữ ký APK
│   └── SettingsActivity.kt        # Offline Toolchain, Cloud Build & Editor settings
└── util/ApkInstaller.kt           # Cài đặt & chia sẻ APK qua FileProvider
```

## Build DroidForge IDE APK

```bash
gradle assembleDebug --no-daemon
```

APK đầu ra nằm tại `app/build/outputs/apk/debug/app-debug.apk`.
Hoặc vào tab **Actions** trên GitHub để tải artifact `DroidForgeIDE-debug-apk`.

## Thiết lập Offline Build trên điện thoại

1. Mở **Cài đặt → Offline APK Toolchain**.
2. `ECJ Java Compiler` và `APKSigner` đã được **tích hợp sẵn** trong APK.
3. Nhấn tải hoặc nhập tệp cục bộ cho: `android.jar` (API 34), `aapt2` (arm64-v8a), `d8.jar`.

## Thiết lập Cloud Build (GitHub Actions)

1. Tạo Personal Access Token trên GitHub với quyền `repo` và `workflow`.
2. Mở **Cài đặt → Cloud Build**, điền Token, Owner, Repo, Branch (`main`), Workflow (`android-build.yml`).
3. Nhấn **Kiểm tra kết nối**, chuyển chip trên thanh công cụ IDE sang **Cloud**, nhấn ▶ **Xuất APK**.
