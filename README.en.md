# PhonePad – turn your phone into a PC gamepad

[Tiếng Việt](README.md)

Install PhonePad on an Android phone and run **PhonePad.exe** on a Windows PC. The phone becomes a low-delay
gamepad or keyboard over Wi-Fi, USB tethering or Bluetooth, and can also show the PC's picture. Up to 4 players.
PhonePad speaks 12 languages: English, Tiếng Việt, 简体中文, Español, Português, Français, Deutsch, Русский, 日本語,
한국어, Bahasa Indonesia, ไทย.

## Download

Get both files from **[Releases](https://github.com/cowphuc123/PhonePad/releases/latest)**:

| File | For |
|---|---|
| `PhonePad-PC-v….exe` | Windows 10/11, a single file |
| `PhonePad-Android-v….apk` | Android 8 or newer |

## Start

1. On the PC, open the exe. Allow it on **Private** networks when the Windows firewall asks.
   The exe is not code-signed, so SmartScreen may warn: *More info → Run anyway*.
2. On the phone (same Wi-Fi), open PhonePad and tap your PC. Not listed? Enter the IP shown in the PhonePad window.
3. The first time, enter the 6-digit PIN shown in the PhonePad window.

- **Xbox controller layouts** need the ViGEmBus driver: click *Install driver* in the PhonePad window.
- **PC picture:** tap 📺 in the app. The first time, click *Download ffmpeg* in the PhonePad window.
- **Your own layouts:** tap *Edit* in the app. Layouts are stored on the PC and shared by all phones.
- **Bluetooth:** pair the phone with the PC once in Bluetooth settings. Buttons work well, the picture is blurrier.

## Security

Only phones paired with the PIN can control the PC, and every packet is signed. The PC picture is **not encrypted**
on the network, so use PhonePad on a network you trust. See the [privacy policy](PRIVACY.md).

## Translations

The texts are in [`lang/`](lang), one file per language. They were machine-translated, so corrections are welcome.
After changing them, run `python tools/gen_lang.py`.
