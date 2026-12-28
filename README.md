# FMD Orange

Find, ring, lock and track your own Android phones through your own server. Either phone can find the other.

This is a fork of [FMD](https://fmd-foss.org) by Nulide, Thore Goebel and contributors. It isn't affiliated with or supported by them. See [UPSTREAM.md](UPSTREAM.md) for the exact versions and [CHANGELOG.md](CHANGELOG.md) for what is different.

| Folder | What |
|---|---|
| `android/` | The app. Signed APKs are in the [releases](https://github.com/TheOrangeStuff/fmd-orange/releases). |
| `server/` | Go server and web interface. Image: `ghcr.io/theorangestuff/fmd-orange-server` |
| `unraid/` | Unraid container template |

## Server

Run the image with a folder mounted at `/var/lib/fmd-server/db`, and put it behind a reverse proxy **with HTTPS**. Signing in doesn't work without it. Set `FMD_REGISTRATIONTOKEN` to a long random value so that nobody else can create accounts. All settings are listed in [config.example.yml](server/config.example.yml); each one can be set as an environment variable with the prefix `FMD_`.

## App

1. In [Obtainium](https://obtainium.imranr.dev), add `https://github.com/TheOrangeStuff/fmd-orange`.
2. On each phone: Settings → FMD Server, enter your server's address, and register **a separate account for that phone** with the registration token.
3. Grant the permissions the app asks for, and turn off battery optimisation for it.
4. On each phone: Devices → Link a device, and sign in with the *other* phone's account.

Erasing a phone remotely only works after you enable it on that phone and set an erase password. Taking pictures remotely must be allowed under Settings → FMD Server → Change permissions.

## Privacy

Locations, status records, pictures and commands are encrypted on the phones. The server can't read them, but it can see usernames, IP addresses and when something is sent. Linking a phone stores that phone's account key on your phone, so whoever controls one linked phone can also find the other.

Maps come from OpenStreetMap, which can see which area you look at.

## Releasing

Set the version in `android/app/build.gradle` (also raise `versionCode`) and `server/constants/constants.go`, add it to the changelog, then push a tag such as `v1.0.1`. The signing key is in the repository secrets `FMD_KEYSTORE_B64` and `FMD_KEYSTORE_PASSWORD`.

## License

GPL-3.0-or-later, like the original.
