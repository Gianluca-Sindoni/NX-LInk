# NX Link

Lightweight Android app to browse and download photos, videos, and RAW (.SRW) files from Samsung NX cameras over Wi-Fi (MobileLink) or via an SD card adapter.

Tested on **Samsung NX500** (may also work on other NX models supporting MobileLink).

## Features
- Wi-Fi discovery and transfer via MobileLink / UPnP
- Local SD card reading via SAF (select the DCIM folder on first launch; long-press **Read SD card** to change it)
- Multi-select with drag-to-select and day-level toggles
- Background downloads with a progress notification and cancel action
- Saves files to:
  - Pictures/NX Photo (JPG)
  - Pictures/NX Photo raw (.SRW)
  - Movies/NX Photo (MP4)
- In-app language switcher: Italian, English, Spanish, French, German

## Usage
1. **Wi-Fi**: Start MobileLink on the camera, connect your phone to the camera's Wi-Fi network (e.g. AP_NX500), open **NX Link**, and tap **Connect camera**.
2. **SD card**: Plug in your SD card adapter, tap **Read SD card**, and choose the DCIM folder when prompted.
3. **Download**: Long-press a photo to select, tap the download icon, and choose **JPG only** or **JPG + RAW**.

## Building
Open the project in Android Studio and run **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** (output: pp/build/outputs/apk/debug/app-debug.apk).
