<div align="center">

<img src="docs/brand/banner.svg" width="100%" alt="Newzuku: a modern Shizuku. Every app made for the original works with it, unchanged.">

<br>

[![Release](https://img.shields.io/github/v/release/tnewman-afk/Newzuku?style=flat-square&labelColor=0D1538&color=35E3D0&label=release)](../../releases/latest)
![Android 7+](https://img.shields.io/badge/Android-7%2B-35E3D0?style=flat-square&labelColor=0D1538)
![Root optional](https://img.shields.io/badge/root-optional-8FB4FF?style=flat-square&labelColor=0D1538)
![Compatibility 118 of 121](https://img.shields.io/badge/compatibility-118%20of%20121-35E3D0?style=flat-square&labelColor=0D1538)
[![Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-B7A6FF?style=flat-square&labelColor=0D1538)](LICENSE)

**[Download](../../releases/latest)** · **[Install](#installing)** · **[Start on the phone](#starting-it-on-the-phone-recommended)** · **[Start from a computer](#starting-it-from-a-computer-adb)** · **[What is fixed](#what-is-fixed)** · **[Test results](#compatibility)** · **[Build](#building)**

</div>

Newzuku lets ordinary apps use system APIs with the rights of ADB or root. If an app says it needs
Shizuku, it works with Newzuku, with no changes and no new version of the app.

It is built on [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next), which continues
[thedjchi's fork](https://github.com/thedjchi/Shizuku) of the original
[Shizuku](https://github.com/RikkaApps/Shizuku). It has everything they have, and fixes bugs that are
in all of them.

## The short version

| | Shizuku 13.6 | Newzuku |
|---|---|---|
| **The service crashes** | Stays down until you start it by hand | A guard brings it back within a second or two, and apps reconnect |
| **One app's helper fails to start** | Can take the service down for every app | Only that helper fails |
| **An app runs thousands of shell commands** | About 24 KB kept for each, until memory runs out | Keeps next to nothing |
| **You take away a closed app's permission** | Its helper keeps full access until a restart | Stopped at once |
| **Apps in a dual-apps or private space** | Refused without asking you | The normal prompt |
| **`rish` exit codes** | Always `0` | The command's own |

## How it works

```mermaid
flowchart LR
  A["Your app<br/>built for Shizuku"] -- asks --> N["Newzuku service<br/>ADB or root rights"]
  N -- calls --> S["Android system APIs"]
  U["You"] -- allow or deny --> N
  G["Guard process"] -. restarts it after a crash .-> N
```

## Installing

Newzuku replaces Shizuku rather than sitting beside it. Apps look for Shizuku under one fixed
package name, so there can only be one, and Android will not install it over a copy signed by
somebody else:

1. Uninstall Shizuku, or whichever fork you have.
2. Install the APK from the [latest release](../../releases/latest) and [start it on the phone](#starting-it-on-the-phone-recommended). A computer or root works as well.

Apps you had already allowed stay allowed. The list is kept outside the app and survives the switch.

## Starting it on the phone (recommended)

No root and no computer, on Android 11 and later. It needs Wi-Fi once after each restart of the phone,
and any network will do, also one without internet.

1. Connect to Wi-Fi, open Newzuku and tap **Pair**. It leads you through Wireless debugging. This is
   only needed the first time.
2. Tap **Start**. When Android asks about this network, choose **Always allow**.

You can then leave that Wi-Fi, join another or switch it off. Up to Android 16, leaving the network ends
wireless debugging, and that used to take Shizuku with it. Newzuku turns on USB debugging as well when it starts,
which keeps the service up without a cable, and can start it again without a network until the phone
restarts. This is **Keep running when Wi-Fi changes** in Settings, under Wireless debugging.

Turn on **Start on boot** and it starts by itself after a restart, as soon as there is Wi-Fi.

## Starting it from a computer (ADB)

Once, with no root, no Wi-Fi and no wireless debugging. It then runs until the phone restarts.

1. On the phone, turn on **USB debugging** in Developer options and connect it by USB.
2. On Windows, double-click [`pc/Start Newzuku.bat`](pc/Start%20Newzuku.bat). On macOS and Linux, run
   [`pc/start-newzuku.sh`](pc/start-newzuku.sh). Or type it yourself:

   ```
   adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
   ```

3. Unplug.

Leave USB debugging on: the service belongs to ADB and ends with it. The command stays the same after
updates. Restarting the service from the app, and updating the app, do not need the computer again.

Root works as it did.

## What is fixed

Each of these is in the original Shizuku 13.6 and in Shizuku-Next 14.0.47, except where it says
otherwise.

<details open>
<summary><b>The service stopping by itself</b></summary>

- One app's helper process failing to start could take the whole service down for every app.
- Closing a `rish` session closed the same file twice, which could crash the service.
- When the default USB mode is anything but "No data transfer", Android restarts ADB each time the
  screen locks, and Shizuku goes with it. This is the well-known one on Xiaomi and Samsung. The home
  screen now notices and offers to fix it.
- A service that crashed stayed down until somebody started it by hand. A small guard process now
  brings it back within a second or two, and the apps reconnect by themselves.
- The service kept about 24 KB for every shell command an app had ever run, and ran out of memory
  after some eight thousand. An app that checks something every two seconds does that in an afternoon.
  It now keeps next to nothing. The library inside the apps still holds a handle on every one, which
  Android limits to about fifty thousand, so the service replaces itself in good time before that.
- *Shizuku-Next:* its own watchdog could end a healthy service that had only been paused.

</details>

<details>
<summary><b>Permissions</b></summary>

- Taking permission away from an app that was closed left its background helper running, with full
  access, until the next restart. It is stopped at once now.
- Apps in a dual-apps space (Xiaomi, Samsung) or a private space were refused without being asked
  about. They get the normal prompt.
- Two copies of one app, in two profiles, were handed the same helper process. Each has its own.

</details>

<details>
<summary><b>Starting from a computer</b></summary>

- The `start.sh` that most guides still name is back. Later versions had only a command with a random
  part in it that changed with every update.
- After an update the old service kept running until it was started again. It now moves to the new
  version by itself. Where Android refuses the ADB shell the kind of file watch this relied on, it
  also never noticed the app being uninstalled. It does now.

</details>

<details>
<summary><b><code>rish</code></b></summary>

- The exit code was always 0. It is the command's own.
- Normal output came out as errors at random, and real errors were lost.

</details>

<details>
<summary><b>Compatibility that Shizuku-Next had lost</b></summary>

- Allowed apps are started when the service starts, so automations and launchers are back at work
  after a reboot without being opened. Apps you never allowed, and ones you force-stopped, are left alone.
- An app that says who it is when it asks for the service is no longer turned away for not having
  permission yet. Asking is how it gets one.
- `rish` prints what the command prints and nothing else. It had a greeting that ended up in scripts.
- The settings link on the system's App info page works.

</details>

<details>
<summary><b>Smaller things</b></summary>

- *Shizuku-Next:* starting the service killed every process that had `shizuku_server` anywhere in its
  command line, such as a script that was only checking on it.
- *Shizuku-Next:* "Stop process" in the app list does stop the process. Over ADB it said so and did nothing.
- Calls no longer fail at random when another app starts or closes at the same moment.
- *Shizuku-Next:* the maximum refresh rate did nothing on Xiaomi's HyperOS, which has a setting of its own.
  It works there now. HyperOS has no minimum, and the app says so. On any phone that ignores a refresh rate,
  the app no longer claims it was applied.
- *Shizuku-Next:* the log on shared storage has a size limit, and is no longer written to each time
  any app opens.

</details>

## Ultra battery saver on Xiaomi phones

A phone that runs out of battery restarts, and a service started over ADB does not come back from that
by itself. On Xiaomi phones that have Ultra battery saver, Settings starts with a switch that turns it
on at 4%. The service keeps running through it. It is off by default.

HyperOS lets no other app turn the saver on, so Newzuku presses the button in the notification HyperOS
shows at 5%. It gives itself notification access for the few seconds that takes, looks at that one
notification, and gives the access back. If the button is not there, it asks you to turn the saver on.

## Compatibility

Both managers ran the same checks on Android 16, using apps built with the client library as published
for Shizuku 11, 12 and 13:

| | Passed | Failed |
|---|:---:|:---:|
| **Newzuku** 15.0.1 | **118** | 3 |
| Shizuku 13.6.0 | 111 | 7 |

The three that fail on Newzuku fail on the original too. Every line is in
[`compat-test/results`](compat-test/results). To run it yourself:

```
gradlew -p compat-test assembleDebug
python compat-test/run.py SERIAL LABEL
```

The script installs the apps, answers the permission prompts and checks whichever manager is installed.

## Building

JDK 21 and the Android SDK are needed.

```
gradlew :manager:assembleRelease
```

The APK is written to `out/apk`. For your own signing key, create `signing.properties` with
`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS` and `KEYSTORE_ALIAS_PASSWORD`; without it the
debug key is used. Building with `-Pnewzuku.repo=owner/name` turns on update checks and bug report
links for that GitHub repository. By default there are none.

### Releases

Raise `versionCode` and `versionName` in `build.gradle`, then push a tag with the same version:

```
git tag v15.1.0
git push origin v15.1.0
```

[GitHub builds, tests, signs and publishes it](.github/workflows/release.yml). A version with `.r` and a
number after it, such as `v15.1.0.r1`, only goes to people who chose Dev updates. The signing key is a
secret that only the signing job can use, and [`tools/set-signing-key.ps1`](tools/set-signing-key.ps1) puts
it there. GitHub never gives a secret back, so keep a copy of the key somewhere safe.

Phones look for a release twice a day. They download it on Wi-Fi and install it through Shizuku while
the app is not in use, without a prompt. This can be turned off in Settings.
The logo and every icon come from [`tools/make_brand.py`](tools/make_brand.py).

## Credits

- [RikkaW and RikkaApps](https://github.com/RikkaApps/Shizuku) made Shizuku, its service and its API.
- [thedjchi](https://github.com/thedjchi/Shizuku) and [rushiranpise](https://github.com/rushiranpise/Shizuku-Next)
  made the forks this is built on, with their contributors and translators.
- The projects credited by Shizuku-Next for its modules, firewall and interface are listed in
  [its README](https://github.com/rushiranpise/Shizuku-Next#credits).

## License

[Apache 2.0](LICENSE). The API in `api/` is [MIT](api/LICENSE). The typeface of the AI chat, Geist, is
under the [SIL Open Font License](licenses/Geist-OFL.txt).

The original project's README asks forks not to use its package name, its permission names or its
icon. Newzuku has its own name and icon. It does use the package and permission names, because they
are what existing apps look for and nothing else would work with them. Consider that before
distributing it.
