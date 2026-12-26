# AutoPsy

An autopsy for your car: a free OBD-II scanner for Android. No ads, no accounts, no paywalls, no tracking.

## What it does

- **Auto-connect.** One tap tries your last adapter first, then paired Bluetooth adapters, then a Bluetooth LE scan, then the usual Wi-Fi dongle addresses. After that it detects the car's protocol on its own (all 9 OBD-II protocols, 1996 onward).
- **Full system scan.** It reads generic emissions codes (stored, pending and permanent) from every engine and transmission computer, then finds **every module that answers diagnostics** and reads its codes:
  - It sweeps all 11-bit diagnostic IDs (0x700–0x7F7) and records whichever ID answers back. That catches the standard +8 pairs, VW/Audi (+0x6A), Nissan (+0x20) and others without needing per-car tables.
  - It also sweeps 29-bit addresses (Honda/Acura, newer GM, Volvo), GM 0x24x modules, BMW sub-addresses and Toyota's 0x750 body sub-bus.
  - Codes come from UDS (`19 02`). If a module doesn't speak UDS it falls back to KWP2000 (`18 02`), and it switches to the extended session when a module asks for it.
  - Module names come from the module itself (`22 F197`) or from built-in tables for Ford, Toyota, Hyundai/Kia, Nissan, VAG and BMW. Part numbers come from `22 F187`.
- **Clear codes.** You can clear everything (Mode 04 plus `14 FF FF FF` to every module) or one module at a time. Afterwards it re-reads, so you see what really went away. Refusals are explained in plain words, for example "security access denied", which is what the FCA Secure Gateway sends.
- **Live data** for about 55 standard PIDs, using multi-PID requests on CAN cars (6 per round trip) for speed. US or metric units.
- **Freeze frame, readiness monitors, VIN decode** (make and year), and a **share** button that sends a plain-text report.
- **Terminal** for raw AT/ST/hex commands, plus a full adapter log for debugging.

## Adapters

| Works | Notes |
|---|---|
| Any ELM327-compatible adapter, Bluetooth Classic | Most cheap dongles. Pair in Android settings first (PIN 1234 or 0000). |
| Bluetooth LE (OBDLink CX, vLinker MC+/BM+/FS BLE, Vgate iCar Pro BLE, Veepeak BLE, Konnwei, "IOS-Vlink", Carista) | Known service UUIDs: FFF0, FFE0, 18F0, Nordic UART, OBDLink. Unknown ones fall back to "any notify + write characteristic". |
| Wi-Fi (Vgate, Konnwei, Veepeak, generic) | Join the dongle's Wi-Fi first. The app binds its socket to Wi-Fi, so Android can't route it over mobile data. The address can be changed in Settings. |
| OBDLink MX / MX+ / EX (STN chips) | Best overall. These are the only ones that reach Ford MS-CAN and GM single-wire CAN (experimental toggle). |
| **BlueDriver, OBDeleven** | **Will not work.** They're locked to their own apps by design. |

Cheap "v1.5 / v2.1" clones are fine for engine codes and live data. Many of them handle CAN header and filter commands badly, so deep module scans may miss modules on them. A $25–40 vLinker or OBDLink is worth it if you want every module.

## Honest limits

- **Module coverage depends on the car's bus.** On CAN cars (all 2008+ and many earlier) AutoPsy reaches every module the car exposes on the OBD port's main CAN pins (6/14). On **pre-CAN cars** (J1850 GM/Ford/Chrysler, K-line imports, roughly 1996–2007) it reads engine and transmission codes only for now. ABS and airbag on those buses use make-specific protocols that are on the roadmap.
- **Modules behind a second bus** (Ford MS-CAN, GM SW-CAN) need an adapter with the extra transceivers. GM's older GMLAN-only modules (`$A9` service) aren't handled yet.
- **Code descriptions:** about 300 common generic codes are built in, plus subtype and status text for UDS codes. Manufacturer-specific codes (P1xxx, B1xxx, C1xxx, U1xxx…) show as "manufacturer-specific" with a **Look up** button.
- **Secure Gateway** (FCA 2018+): reads work. Clears on gated modules are refused by the car until it's unlocked (AutoAuth or a bypass cable). The app detects this and tells you.
- Never tested on real hardware yet. The protocol engine is tested against a simulated car and adapter (see Tests below).

## Module coding / "hex editing": possible, planned

Yes, it's possible, and the plumbing is already here: UDS reads and writes, manual multi-frame ISO-TP for long requests, extended addressing, and a raw terminal. What a coding mode still needs:

1. **Per-make data maps.** A module's config is a blob of bytes, and you need to know what each bit means. Ford's "As-Built" data is well documented by the community, and VAG long coding is too. Others aren't.
2. **Security unlock** (`27` seed/key). Many writes need it, and the algorithm differs per manufacturer and sometimes per module.
3. **Safety rails:** read and back up first, a battery-voltage check, verify after writing, and one-tap restore.
4. **A solid adapter.** Clones drop frames mid-write, so this mode would require an STN or vLinker adapter.

The sensible first target is Ford As-Built read, edit and restore, because the data is open and Ford modules mostly don't need seed/key for config writes. Reflashing firmware is a different, much riskier job and isn't planned.

## Build

Open the folder in Android Studio, or push it to GitHub. The included workflow runs the engine tests and builds the APK on every push. Every push to `main` becomes a release, so this link always serves the newest build:

```
https://github.com/<owner>/<repo>/releases/latest/download/AutoPsy.apk
```

### Signing key (AutoPsy's own)

Without a key, CI signs with a throwaway debug key, and each new build then won't install over the last one. One-time setup:

```sh
keytool -genkeypair -v -keystore autopsy.jks -alias autopsy -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 autopsy.jks   # copy the output
```

Add these repo secrets: `ANDROID_KEYSTORE_B64` (the base64), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (`autopsy`) and `ANDROID_KEY_PASSWORD` (the `AUTOPSY_*` names work too). Keep `autopsy.jks` backed up somewhere safe and out of the repo (it's in `.gitignore`).

## Layout

```
app/src/main/java/com/harborapps/autopsy/
  core/        pure Kotlin, no Android: ELM327/STN driver, ISO-TP, OBD-II modes, UDS/KWP, module sweep, DTC/VIN/PID decoding
  transport/   Bluetooth Classic (SPP), BLE, Wi-Fi (TCP), auto-discovery
  ui/          Jetpack Compose screens: Home, Codes, Live, More (freeze frame, terminal, settings, log, about)
app/src/test/  simulated ELM327 + car; end-to-end engine test
```

## Tests

`./gradlew testDebugUnitTest` runs the engine against a simulated ELM327 plugged into a fake 2013 F-150. The fake car has a PCM, TCM, ABS, a BCM that refuses clears with "security access denied", a KWP-only module on VW-style IDs, a 29-bit module and a Toyota-style extended-address module. The test checks protocol detection, VIN decoding, multi-PID live data, freeze frame, the full sweep (6 modules found), UDS/KWP code reads, response-pending handling during clears, refusal messages, and a clone adapter that rejects CAN filter commands.

`FaultTest` breaks that simulated car on purpose (silent car, bus errors, lost frames, dropped link, stopped scan, refused addresses and clears, terminal commands) and checks that AutoPsy never reports "no codes" unless the car really said so.
