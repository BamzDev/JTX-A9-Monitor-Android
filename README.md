# JTX A9 Monitor — Android prototype source

This is a first Android Studio prototype based on the user's `VirtualMultimeter 4.7.2` package.

## Confirmed from the supplied PC software

- Serial port is opened at a user-selected baud rate; the PC UI's selected default is **115200 baud**.
- Serial framing is configured by the serial library defaults (the PC code explicitly passes baud rate; this Android prototype uses 8 data bits, no parity, 1 stop bit).
- Input is line-delimited by LF; CR is trimmed.
- Accepted telemetry line prefixes: `qc'`, `zd'`, `dv'`, `db'`.
- Mode commands: `setC\r\n` (VI), `setD\r\n` (diode), `setV\r\n` (volt), `setB\r\n` (power).
- `qc`: current then voltage; an optional third diode field may follow.
- `dv`: voltage.
- `db`: legacy 3/4 fields = current, voltage, mAh[, mWh]; extended 6 fields = current, voltage, power, mAh, mWh, `h:mm:ss`.
- `zd`: legacy one-field realtime diode value; extended 7-field diode payload is also supported by the PC software.
- The PC software validates numeric tokens and normalizes display order. This app mirrors the basic telemetry interpretation; extended diode history is not yet displayed.

## Build

Open this folder in Android Studio, allow Gradle to sync, then Build > Build APK(s). Dependency resolution requires internet access for `usb-serial-for-android:3.8.1`.

## Device notes

- USB VID/PID is explicitly probed as `1A86:7522` (from the user's Android USB descriptor).
- The prototype opens the first serial port at 115200 8-N-1 and requests Android USB permission.
- If it does not connect, test another baud rate only after checking the baud selector in the PC program; the PC program supports 9600 through 921600 and its default selection is 115200.
- Do not use this prototype as a calibrated instrument or for safety-critical measurements until live values have been compared against the JTX display and the PC software.
- The app currently shows telemetry and a raw RX line for protocol verification. Firmware update, device settings, CSV export, and full live graph are not implemented.

## Build APK without installing Android Studio (GitHub Actions)

1. Create a GitHub repository and upload the contents of this project (the files inside this folder, not the outer folder).
2. Use the repository's **Actions** tab and run **Build JTX A9 Monitor APK** (or push to `main`).
3. When the workflow finishes successfully, open that run and download the `JTXA9Monitor-debug` artifact.
4. Extract the artifact ZIP on the phone and install `app-debug.apk`. Android may ask permission to install apps from the browser/file manager.

This cloud build requires a GitHub account and internet access. The APK is a debug build, not a Play Store release.


## Control prototype update

This revision adds Android TX controls based on the supplied VirtualMultimeter desktop serial implementation:
- Mode commands `setC`, `setB`, `setV`, `setD` with up to 3 attempts, 1 second apart, and confirmation from the matching telemetry prefix (`qc`, `db`, `dv`, `zd`).
- Firmware version request `G_VER` with a response timeout.
- Device settings read `GETP ALL`, collecting `PARAMS_BEGIN`, `P,...`, and `PARAMS_END`.
- Single setting write `SETP <id> <value>` with `SETP OK <id>` / `SETP ERR` confirmation.
- Persist settings `SAVEP` with `SAVEP OK` confirmation.
- RX/TX status text for basic troubleshooting.

Important: settings IDs and allowed values must be taken from the actual device's `GETP ALL` response. Do not experiment with arbitrary SETP values. Firmware update/YMODEM is intentionally not included in this Android revision. The existing telemetry parser and USB VID/PID are retained.
