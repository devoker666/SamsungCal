# Samsung Cal

An Android app for calibrating Samsung TVs over the network. It changes picture settings
through Samsung's **IP Control** interface, so **no menus or banners appear on screen**
while your meter is reading. That's the same benefit Calman's IP connection gives, but from your phone.

## Download

**[⬇ Download the latest APK](https://github.com/devoker666/SamsungCal/releases/latest/download/SamsungCal.apk)**

Older versions are on the [Releases page](https://github.com/devoker666/SamsungCal/releases).

## Install

1. Open the downloaded `SamsungCal.apk` on your Android phone (Android 8 or newer).
2. When Android asks, allow your browser or file manager to **install unknown apps**.
3. Updates install over the previous version, so your pairing and backups are kept.

## Set up the TV (once)

1. On the TV, go to **Settings → All Settings → Connection → Network → Expert Settings → IP Remote** and set it to **Enable**.
   (On 2021 and older models, Network is under **General**.)
2. Give the TV a fixed IP address, for example a DHCP reservation in your router.
3. Make sure your phone is on the same Wi-Fi network as the TV and that no VPN is active.

## Use

1. Enter the TV's IP address. The port is **1516** for 2020 and newer TVs, **1515** for 2019 and older.
2. Tap **Pair** and accept the prompt on the TV. This is only needed once.
3. Tap **Backup** before changing anything. Give it a name (the default is the picture mode,
   SDR/HDR10/HLG and the date). **Backups** lists them: tap one to **Restore**, **Export** or **Delete** it.
   Backups live inside the app and are deleted if you uninstall it, so **Export** the ones you want to
   keep (to Downloads, Google Drive, …). **Import…** in the Backups list loads an exported `.json` file back.
   **Disconnect** forgets the pairing on the phone.

   Backup and Restore cover everything in the current picture mode, including settings the TV
   normally locks: they briefly turn 20 point mode On, set Colour Space to Custom and (in SDR) set
   Gamma to BT.1886, then put each switch back to its saved value. Gamma is only restored when the
   TV is showing the same kind of content (SDR/HDR) as when the backup was taken.
4. Make your adjustments on the three tabs:
   - **Main:** backlight, contrast, brightness, colour, tint, sharpness, colour tone, local dimming,
     gamma (which follows the content: 2.2/BT.1886 for SDR, ST.2084 for HDR10, HLG), 2-point white balance, RGB Only mode.
   - **20-point:** all 20 white-balance steps in one grid. Turn **20 point mode** on first.
     **Reset all 20 points to 0** clears them (the 2-point section has its own reset).
   - **CMS:** all 6 colours in one grid. Set **Colour Space** to **Custom** first.
     **Reset all colours to 50** puts every colour back to the TV's default.

   The reset buttons work in any state: they briefly turn 20 point mode On or set Colour Space to
   Custom, reset, then put the switch back.

Tips:

- Tap **−/+** to change a value by 1, or **hold** it to keep stepping (it speeds up after ten steps). Tap the number to type a value.
  Shadow Detail and the gamma adjustments have only a few steps, so they change on taps only.
- Quick repeated taps are combined into a single write. A **yellow** number means the write is still pending, and **white** means the TV has confirmed the value.
- The status line shows each result and how long it took. **✗** means the TV refused the change, usually because the
  current mode doesn't allow it (for example, CMS values when Colour Space isn't Custom).

Settings apply to the **current picture mode and input**, just like the TV menu. When the TV switches
between SDR and HDR, the app notices the new picture mode and reloads the tab you're on.

## Compatibility

Tested on a Calman-Ready Samsung TV (2020+, IP Control port 1516). Other Samsung TVs that support
IP Control should work, but some models expose fewer controls; those show as "–" or ✗.

## Troubleshooting

| Problem | Fix |
| --- | --- |
| Pair fails straight away | Enable **IP Remote** on the TV, check the IP address and port, and turn off any VPN on the phone. |
| No prompt appears on the TV | The TV must be on, showing normal video (not Art Mode), with no menu open. |
| A control shows ✗ | That control isn't available in the current mode or for the current content. |
| Everything stopped working | Unplug the TV from the wall for 60 seconds and tap **Read** again. |

## Build it yourself

Every push to `main` builds the APK with GitHub Actions (`.github/workflows/build.yml`) and publishes it
as a release named after `versionName` in `app/build.gradle`. Bump `versionCode` and `versionName` to publish a new version.

Signing: the release key is kept in the repository secrets `KEYSTORE_B64` (base64 of the keystore) and
`KEYSTORE_PASSWORD`. Builds without those secrets, such as forks, are signed with the standard debug key instead,
so they can't install over the official app.

The app is plain Java with no dependencies beyond the Android SDK, so you can also build it locally with
`gradle assembleRelease`.

## Credits

Protocol details come from [TheFab21/ha-samsungtv-smart](https://github.com/TheFab21/ha-samsungtv-smart) (Apache-2.0).
This app isn't affiliated with Samsung or Portrait Displays (Calman). Use it at your own risk, and back up your settings first.
