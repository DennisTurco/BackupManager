# Building the Windows installer

BackupManager ships as an [Inno Setup](https://jrsoftware.org/isinfo.php) installer that wraps the
Electron app packaged by electron-builder. There are two editions, built from the same sources:

| Edition  | Script                                        | Output (`installer\dist\`)              | Subscription |
|----------|-----------------------------------------------|----------------------------------------|--------------|
| Standard | `installer/BackupManager_installer.iss`       | `BackupManager-<ver>-Setup.exe`        | Not required: every feature is always active |
| Demo     | `installer/BackupManager_installer_demo.iss`  | `BackupManager-<ver>-Demo-Setup.exe`   | Enabled, with a 1 month free trial |

Both edition scripts only set a couple of macros and `#include` `installer/BackupManager_common.iss`,
which holds the whole installer definition. Change the common file, not the edition scripts, and never
compile the `.iss` files directly: they stop with an error, because the version and the package come from
`installer/build.ps1`.

## Prerequisites

| Tool | Notes |
|------|-------|
| JDK 21 | Used by the Maven wrapper to build the backend |
| Node.js 20+ / npm 10+ | Used to build and package the Electron app |
| [Inno Setup 6.3+](https://jrsoftware.org/isdl.php) | 6.3 or newer is required for `ArchitecturesAllowed=x64compatible` |
| `jre\` folder in the repository root | A Windows x64 Java 21 runtime. It is **not** in git (`/jre/` is ignored): copy a JRE/JDK there before packaging. It is bundled into the app so users don't need Java installed |

## Build

From the repository root:

```powershell
.\installer\build.ps1
```

The script builds the backend JAR, packages the Electron app, checks the package and compiles both editions
into `installer\dist\` (ignored by git). It stops at the first error, and an installer reaches `dist` only if
everything went well. The check fails with "Incomplete package" if the app, the backend, the JRE or the
configuration is missing, and with "Wrong package version" if `BackupManager.exe` is not the version being released.

The app is packaged in a temporary folder (`%TEMP%\shard-build\BackupManager`), not in the repository, so VS Code
can't lock `app.asar`. Stop a debug session first: a running backend locks the JAR in `target\`.

The "Build Windows installers" GitHub Action runs the same script.

All Shard projects are built this way: `installer\build.ps1`, `installer\dist\`, `<App>-<version>-Setup.exe`.

## Releasing a new version

```powershell
cd ui
npm version 3.2.0 --no-git-tag-version
```

This updates `ui/package.json`, its lock file and the `VERSION` shown in the app
(`src/main/resources/res/config/config.json`, through `ui/scripts/sync-version.mjs`). The installer takes the
version from `package.json`.

After building, add the SHA-256 printed by the script to `ShardPrograms.cs` in Shard Control, so its deep scan
recognises the new unsigned exe.

## What the installer does

- Installs per user (`{autopf}\BackupManager`, usually `%LOCALAPPDATA%\Programs\BackupManager`), with no
  administrator prompt. An existing installation is upgraded in its current folder.
- Supports Italian and English.
- **Start with Windows** (task selected by default): adds an `HKCU\...\Run` entry that launches
  `BackupManager.exe --background`, which starts hidden in the tray. Automatic backups only run while the
  app is running. The entry is removed on uninstall.
- Optional desktop shortcut; Start menu shortcuts are always created.
- Closes a running BackupManager (including its Java backend process) before installing and before
  uninstalling.
- Upgrades from the old Swing installer in place (same `AppId`) and removes its leftovers
  (`jre\`, `src\`, `config.enc`, `README.md` next to the exe).
- Never touches user data: the database and settings live in `Documents\Shard\data`, logs in
  `%USERPROFILE%\.backupmanager\logs`.

### Demo edition

On a machine with **no** BackupManager database yet, the demo installer writes a `.demo-init` marker
in `Documents\Shard\data`. On first launch the backend (`ProductionDatabaseInitializer`) sees it while
creating the new database, applies `db/003_enable_demo_version.sql` (subscription enabled, 1 month trial)
and deletes the marker. If a database already exists nothing changes, so existing users keep their data
and settings.

The standard installer deletes any leftover marker, so a database created later is never turned into a
demo by accident.

## Testing

Test the installer in a virtual machine or on a spare Windows user account: installing on your
development machine registers the app in "Apps & features", creates the autostart entry and uses your
real `Documents\Shard\data` database. Check at least:

1. A fresh install of each edition: the app starts, the tray icon appears, and the Subscription page
   shows "not required" (standard) or the trial (demo).
2. An upgrade over the previous version keeps configurations and history.
3. Uninstall removes the app, the shortcuts and the autostart entry, and leaves `Documents\Shard\data`.

## Troubleshooting

**The installed app can't start the backend.** Check that `resources\jre\bin\java.exe` and
`resources\backend.jar` exist in the install folder. If `jre\` is missing, it wasn't in the repository
root when the installer was built.

**The installer is large (~250 MB).** Most of it is the bundled runtime: if `jre\` is a full JDK
(~300 MB), replacing it with a runtime built by `jlink` (only the modules the backend needs) makes the
installer much smaller.
