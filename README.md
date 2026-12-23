<div align="center">

<img src="docs/brand/newzuku.svg" width="128" alt="Newzuku">

# Newzuku

A modern Shizuku. Every app made for the original works with it, unchanged.

</div>

Newzuku lets ordinary apps use system APIs with the rights of ADB or root. It is built on
[Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next), which continues
[thedjchi's fork](https://github.com/thedjchi/Shizuku) of the original
[Shizuku](https://github.com/RikkaApps/Shizuku). It has everything they have, and fixes bugs that
are in all of them.

## Installing

Newzuku replaces Shizuku rather than sitting beside it. Apps look for Shizuku under one fixed
package name, so there can only be one, and Android will not install it over a copy signed by
somebody else:

1. Uninstall Shizuku, or whichever fork you have.
2. Install the Newzuku APK and start it as usual: wireless debugging, a computer, or root.

Apps you had already allowed stay allowed. The list is kept outside the app and survives the switch.

## Starting it from a computer (ADB)

Once, with no root and no wireless debugging. It then runs until the phone restarts.

1. On the phone, turn on **USB debugging** in Developer options and connect it by USB.
2. On Windows, double-click [`pc/Start Newzuku.bat`](pc/Start%20Newzuku.bat). On macOS and Linux, run
   [`pc/start-newzuku.sh`](pc/start-newzuku.sh). Or type it yourself:

   ```
   adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
   ```

3. Unplug.

Leave USB debugging on: the service belongs to ADB and ends with it. The command stays the same after
updates. Restarting the service from the app, and updating the app, do not need the computer again.

Root and wireless debugging work as they did.

## What is fixed

Each of these is in the original Shizuku 13.6 and in Shizuku-Next 14.0.47, except where it says
otherwise.

**The service stopping by itself**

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

**Permissions**

- Taking permission away from an app that was closed left its background helper running, with full
  access, until the next restart. It is stopped at once now.
- Apps in a dual-apps space (Xiaomi, Samsung) or a private space were refused without being asked
  about. They get the normal prompt.
- Two copies of one app, in two profiles, were handed the same helper process. Each has its own.

**Starting from a computer**

- The `start.sh` that most guides still name is back. Later versions had only a command with a random
  part in it that changed with every update.
- After an update the old service kept running until it was started again. It now moves to the new
  version by itself. Where Android refuses the ADB shell the kind of file watch this relied on, it
  also never noticed the app being uninstalled. It does now.

**`rish`**

- The exit code was always 0. It is the command's own.
- Normal output came out as errors at random, and real errors were lost.

**Compatibility that Shizuku-Next had lost**

- Allowed apps are started when the service starts, so automations and launchers are back at work
  after a reboot without being opened. Apps you never allowed, and ones you force-stopped, are left alone.
- An app that says who it is when it asks for the service is no longer turned away for not having
  permission yet. Asking is how it gets one.
- `rish` prints what the command prints and nothing else. It had a greeting that ended up in scripts.
- The settings link on the system's App info page works.

**Smaller things**

- *Shizuku-Next:* starting the service killed every process that had `shizuku_server` anywhere in its
  command line, such as a script that was only checking on it.
- *Shizuku-Next:* "Stop process" in the app list does stop the process. Over ADB it said so and did nothing.
- Calls no longer fail at random when another app starts or closes at the same moment.
- *Shizuku-Next:* the maximum refresh rate did nothing on Xiaomi's HyperOS, which has a setting of its own.
  It works there now. HyperOS has no minimum, and the app says so. On any phone that ignores a refresh rate,
  the app no longer claims it was applied.
- *Shizuku-Next:* the log on shared storage has a size limit, and is no longer written to each time
  any app opens.

## Ultra battery saver on Xiaomi phones

A phone that runs out of battery restarts, and a service started over ADB does not come back from that
by itself. On Xiaomi phones that have Ultra battery saver, Settings starts with a switch that turns it
on at 4%. The service keeps running through it. It is off by default.

HyperOS lets no other app turn the saver on, so Newzuku presses the button in the notification HyperOS
shows at 5%. It gives itself notification access for the few seconds that takes, looks at that one
notification, and gives the access back. If the button is not there, it asks you to turn the saver on.

## Compatibility

[`compat-test/`](compat-test) has three small apps built with the client library as published for
Shizuku 11, 12 and 13, and a script that installs them, answers the permission prompts and runs the
same checks against whichever manager is installed:

```
gradlew -p compat-test assembleDebug
python compat-test/run.py SERIAL LABEL
```

## Building

JDK 21 and the Android SDK are needed.

```
gradlew :manager:assembleRelease
```

The APK is written to `out/apk`. For your own signing key, create `signing.properties` with
`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS` and `KEYSTORE_ALIAS_PASSWORD`; without it the
debug key is used. Building with `-Pnewzuku.repo=owner/name` turns on update checks and bug report
links for that GitHub repository. By default there are none.

The logo and every icon come from [`tools/make_brand.py`](tools/make_brand.py).

## Credits

- [RikkaW and RikkaApps](https://github.com/RikkaApps/Shizuku) made Shizuku, its service and its API.
- [thedjchi](https://github.com/thedjchi/Shizuku) and [rushiranpise](https://github.com/rushiranpise/Shizuku-Next)
  made the forks this is built on, with their contributors and translators.
- The projects credited by Shizuku-Next for its modules, firewall and interface are listed in
  [its README](https://github.com/rushiranpise/Shizuku-Next#credits).

## License

[Apache 2.0](LICENSE). The API in `api/` is [MIT](api/LICENSE).

The original project's README asks forks not to use its package name, its permission names or its
icon. Newzuku has its own name and icon. It does use the package and permission names, because they
are what existing apps look for and nothing else would work with them. Consider that before
distributing it.
