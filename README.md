# NX Link — Quick Guide

Lightweight, ad-free Android app to view and download photos and videos from **Samsung NX** cameras via Wi-Fi, or directly from an **SD card** using an OTG adapter (including **RAW .SRW** files via SD card).

*Tested on Samsung NX500 (may also work on other NX series models with MobileLink).*

### 1. Installation
- Download the `.apk` file and open it on your phone.
- If prompted, allow installation from *Unknown sources* (and if a generic Play Protect warning appears, tap *More details → Install anyway*).
- On first launch, grant the requested permissions for local network and notifications (needed to discover the camera and show download progress).

### 2. Language
- On the home screen, tap the language button in the top-right corner to choose between **Italiano, English, Español, Français, and Deutsch**.

### 3. Wi-Fi Connection (MobileLink)

1. **On your camera:** press the physical **MOBILE** button and select **MobileLink** (not Remote Viewfinder or Quick Transfer).

| NX1 (back) | NX500 (top) | Select MobileLink |
| :---: | :---: | :---: |
| <img src="nx1.png" width="220" alt="NX1 MOBILE button" /> | <img src="nx500.png" width="220" alt="NX500 MOBILE button" /> | <img src="mobilelink.png" width="220" alt="Select MobileLink on the camera" /> |

2. **On your phone:** go to **Settings → Wi-Fi** and connect to the camera's network (e.g., `AP_NX500...` or `AP_NX1...`). If Android asks whether to keep the connection without Internet, tap **Yes / Keep**.  
   <img src="wifi.png" width="220" alt="Connect to camera Wi-Fi" />

3. **Open NX Link:** tap **Connect camera** (in the top-right corner you can switch the app language between IT/EN/ES/FR/DE).  
   <img src="app.png" width="220" alt="Tap Connect camera in NX Link" />

* **RAW limitation:** Samsung does not allow transferring **RAW (`.SRW`)** files over Wi-Fi (MobileLink), so Wi-Fi transfers only support **JPG and video**. To download RAW files, use an SD card adapter.

### 4. Reading from an SD Card (USB-C / OTG Adapter)
- Plug the SD card adapter into your phone and tap **Read SD card**.
- On first use, you will be asked to select the camera's **DCIM** folder. Once confirmed, the app will remember it for future sessions.
- To change the folder later, **long-press** the *Read SD card* button.

### 5. Gallery, Selection & Downloads
- **Preview & zoom:** tap a photo to open it; swipe left/right to switch photos, pinch or double-tap to zoom.
- **Multi-select:** long-press a photo to enable selection mode; **drag your finger** across multiple thumbnails to select them in bulk, or tap the **date** to select/deselect the entire day.
- **Download:** tap the download icon in the top-right corner. When reading from an SD card with paired RAW files available, the app will ask whether to download **JPG only** or **JPG + RAW**.
- **Background downloads:** you can lock the screen or switch apps; a **notification** will show a progress bar and a **Cancel** button.
- **Back button / gesture:** in the gallery, it first clears the active selection, then returns to the home screen.

### 6. Where to Find Saved Files
- **JPG:** `Pictures/NX Photo`
- **RAW (.SRW):** `Pictures/NX Photo raw` *(SD card mode only)*
- **Video:** `Movies/NX Photo`
- Already downloaded photos display a small checkmark (**✓**) in the bottom-right corner of the grid and are automatically skipped in future downloads.



## Disclaimer & License
**NX Link** is an independent, unofficial open-source project and is **not** affiliated with, endorsed by, or supported by Samsung Electronics.

This software is provided **"AS IS"**, without warranty of any kind, express or implied. By downloading or using it, you agree that the author is not liable for any data loss, SD card corruption, failed transfers, connection drops, or hardware/firmware issues on your camera or phone. Always back up important files and use reliable cables/adapters.

Released under the **MIT License** (see `LICENSE`).
