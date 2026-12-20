# APKS Installer

An Android installer for `.apks`, `.apkm`, `.xapk`, split APK archives, and standalone APK files.

Chinese documentation: [README.md](README.md)

## Highlights

- Selects compatible splits using device ABI, density, language, and feature metadata.
- Supports system `PackageInstaller` sessions without root.
- Supports privileged installation through Root, wireless ADB, Shizuku, or a manual shell service.
- Supports OBB extraction in privileged mode.
- Accepts `VIEW` and `SEND` intents from file managers and other applications.

## Installation modes

| Capability | System session | Privileged mode |
| --- | --- | --- |
| Root or computer required | No | Root, wireless ADB, Shizuku, or manual shell |
| Split APK installation | Yes | Yes |
| Silent installation | No | Yes |
| Google Play installer identity | No | Yes |
| Downgrade and permission grant | No | Yes |
| Automatic OBB placement | No | Yes |

## Build

Requirements are JDK 17+, Android SDK Platform 36, and Build-Tools 37.0.0.

```bash
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
./gradlew assembleRelease
```

## Security boundaries

- The app inspects package metadata and does not modify APK contents before installation.
- Selected archives are copied into the app-private cache. A single input is limited to 4 GB, archives are limited to 10,000 entries, and declared uncompressed size is limited to 16 GB.
- Privileged mode executes system package, file, and permission commands. Only connect services you trust.
- Downgrade, permission grants, installer identity spoofing, and automatic OBB placement are available only in privileged mode.
- Use this project only for packages you are legally allowed to install. Report security issues privately through the maintainer contact channel.

## License

For installing packages you legally own or are authorized to install.
