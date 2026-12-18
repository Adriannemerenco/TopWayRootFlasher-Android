# TopWay RootFlasher — Android port

An Android port of the Windows (.NET/WinForms) `TopWay RootFlasher`, which roots a
**TS105 / UIS7865** car head unit by flashing a Magisk-patched `init_boot` image.

It ships **both** front-ends the desktop tool implies, over one shared, verified core:

| Mode | Where it runs | How it reaches the head unit |
|------|---------------|------------------------------|
| **Host** | a phone/tablet | the ADB protocol over **Wi-Fi debugging** (`ip:port`) **or USB-OTG**, exactly as the PC did — no `adb.exe` needed |
| **Self-root** | the TS105 itself | locally: the factory `run-as` marker + `dd`, no second machine and no ADB |

The user picks the mode on launch; everything downstream is identical. The UI is in
**English** (default); all user-facing text lives as literals in the Compose sources and
the core, ready to be lifted into resources for other locales.

## Module layout

```
Android/
├── core/            Pure Kotlin/JVM. The whole flashing brain — no Android deps.
│   ├── Firmware.kt      OTA payload.bin parse (protobuf manifest, REPLACE/_BZ/_XZ/ZERO), SHA-256 verified
│   ├── BootImage.kt     init_boot v4 / 8 MiB / ramdisk validation
│   ├── Hashing.kt       SHA-256 helpers
│   ├── Shell.kt         the one seam: run() / shell() / root(marker)   ← both modes implement this
│   ├── Marker.kt        hash-gated run-as marker + Magisk hash from bundled data
│   ├── Flasher.kt       checks → host backup → dd → read-back verify → auto-rollback → pm install
│   └── MagiskCheck.kt   post-setup root confirmation (su -v MAGISKSU, id uid=0 magisk)
├── transport-adb/   Host backend (Wi-Fi): AdbShell (dadb) + AdbKeys (adb RSA identity)
├── transport-local/ Self-root backend: LocalShell (ProcessBuilder + run-as)
└── app/             Jetpack Compose wizard (mode picker → Files / Connection / Install / Finish)
    └── usb/             Host backend (USB-OTG): UsbAdb (ADB wire protocol over bulk endpoints) + UsbConnector
```

Package: `org.rootflasher`.

`core` is a faithful, line-for-line port of the desktop app's `Source/*.cs`. The three
`Shell` calls (`run`/`shell`/`root`) are the exact seam the C# `IAdbClient` provided, which
is why the same `Flasher` drives both an ADB connection and a local root shell unchanged.

## What is verified, and what is not

**Verified here (offline, no device):**

- `core` is proven by `SelfTest.kt` — a port of the desktop `SelfTests.cs` + its `FakeShell`.
  Run against the real ROM `V17.1.1_20261130.171142_APP-THEME1.zip`, it extracts
  stock `init_boot` with SHA-256
  `3a353af5b7172f09278187339b000ff25f9f0bb7e92b7f5f73deef68c0f000d2` — **byte-for-byte the
  same hash hard-coded in the C# self-test** — and passes all 17 checks
  (full OTA extraction incl. BZip2; every Flasher failure/rollback path; the Magisk check).
- All four Gradle modules compile with AGP 8.7.3 / Kotlin 2.0.20, and `:app:assembleDebug`
  produces a signed `app-debug.apk` with the bundled assets stored uncompressed.

**NOT verifiable without a real TS105 (structured against clean interfaces, reviewed only):**

- the Wi-Fi ADB transport (`AdbShell`/dadb) and the on-device `run-as` → `dd` path (`LocalShell`);
- the USB-OTG transport (`usb/UsbAdb` — a hand-written ADB wire-protocol client; see below);
- Android 11 wireless **pairing** (the 6-digit SPAKE2 + TLS handshake). Host mode instead
  connects straight to the Wi-Fi-debugging `ip:port`, which raises the "Allow debugging?"
  RSA prompt on the unit — the same trust step as USB ADB on the desktop. If your unit
  requires pairing first, pair once with a desktop `adb pair`, then use this app to connect.

Treat the first real flash as a bring-up: the core's safety invariants (pre-write hash of
the stock partition, host-side verified backup, read-back verification, auto-rollback) are
intact, but the transport underneath them has not met hardware yet.

## Build

Requires JDK 17 and the Android SDK (platform 34). `local.properties` points at the SDK —
edit it for your machine.

```bash
cd "TopWay RootFlasher/Android"
./gradlew :app:assembleDebug           # -> app/build/outputs/apk/debug/app-debug.apk
```

Or open the `Android/` folder in Android Studio and Run. Versions are pinned to what the
local Studio already caches (AGP 8.7.3, Kotlin 2.0.20, Compose BOM 2024.09.00, Gradle 8.11.1).

## Run the core self-test

```bash
./gradlew :core:selfTest -Prom=D:/TS105/ROMs/V17.1.1_20261130.171142_APP-THEME1.zip \
                         -Pdata="D:/TS105/TopWay RootFlasher/data"
```

`data` must contain `init_boot_p.img`, `Magisk-v30.4.apk`, `magisk.sha256`,
`factory-run-as.bin` (the same files bundled into the app under `app/src/main/assets/`).

## Bundled data

The 8 MiB patched `init_boot`, the Magisk 30.4 APK, its expected hash, and the factory
`run-as` helper ship inside the APK (`app/src/main/assets/`) and are copied to app-private
storage on first launch. Only the large firmware ZIP is chosen at runtime (Storage Access
Framework); a `content://` pick is copied to cache so the parser can open it with random
access.

## USB-OTG (host mode)

Implemented in `app/src/main/kotlin/org/rootflasher/usb/`:

- **`UsbAdb`** — a self-contained ADB client that speaks the wire protocol directly over
  USB bulk endpoints (there is no `adb.exe` on Android, and `dadb` is socket-only). It does
  the `CNXN`/`AUTH` handshake with RSA signing (PKCS#1 v1.5 + the SHA-1 DigestInfo prefix,
  matching adb's `RSA_sign`), `shell,v2` so the core keeps its real exit codes, and the
  `sync:` `SEND`/`RECV` used by push/pull. Flow control is OKAY-gated per the AOSP spec.
- **`UsbConnector`** — finds the head unit's ADB interface (class `0xFF`/sub `0x42`/proto
  `0x01`), requests USB permission, claims the interface, and returns a connected
  `UsbAdbShell` (another implementation of the core `Shell` seam).

On the Connection step in host mode, **Connect over USB** uses this path; **Check
connection** uses Wi-Fi. The protocol is implemented to spec but, like the other
transports, is only confirmable against a physical OTG-attached TS105.

## Safety

This tool writes a bootloader-adjacent partition. It refuses to proceed unless the
bootloader reports unlocked, the device is a `uis7865`, the factory `run-as` is the verified
one, and every image hash matches. The unit's OS build may differ from the chosen firmware
ZIP: it is accepted only when its live `init_boot` is byte-identical to that ZIP's stock image
(or already the chosen patch), so any later build that ships the same `init_boot` (e.g. the
May through Dec 2026 V17.1.1 builds) works with the same ZIP and patch. It always backs up stock `init_boot` (verified)
before writing and rolls back automatically on a failed write. Keep the unit powered during
the write step.
