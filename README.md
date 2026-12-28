# Repo Tickets

A Jira-like ticket tracker for Android that uses two GitHub repositories as its backend: one for the tickets, and one for the settings, which only admins can change. There is no server: every user has their own GitHub token, and saves are commits in these repositories.

## Features

- Several projects, each with its own columns (statuses), fields and sprints
- Milestones contain tasks and bugs, and these contain steps
- Board, sprints, backlog and milestone progress
- Your own fields: numbers, text, yes or no, dates and lists of options, for the ticket types you choose
- Comments
- Admins and regular users. GitHub enforces the difference, not just the app.
- Unsaved changes survive when Android closes the app

The app needs an internet connection. While it's open, it checks for changes every 60 seconds, or less often if you prefer. There are no notifications. Tickets can't be deleted, only moved to "won't do". There is no history screen, because Git's own history shows who changed what.

## Requirements

Android 8.0 (API 26) or newer, up to Android 17 (API 37), and a GitHub account.

## Setup

1. Create a personal access token on github.com. A classic token needs the `repo` scope. A fine-grained token only works for repositories of your own account or your organization, and needs read and write access to Contents, and also to Administration if the app should create the repositories.
2. Enter the token and the address of the settings repository in the settings, and connect.
3. If that repository doesn't exist or is empty, the app explains the choices and creates both repositories.

Existing repositories must be empty or created by this app. Repositories created by earlier versions of the app, including those with only one repository, don't work with this one and can't be converted.

### Admins and regular users

Regular users can create, edit and move tickets, and write comments. Only admins can change projects, sprints, columns and fields. An admin is anybody who can write to the settings repository. You invite people on GitHub:

| Settings repository | Regular users | Admins |
|---|---|---|
| Private, in an organization | Read on settings, Write on tickets | Write on both |
| Public, in a personal account | Invite only to tickets | Invite to both |
| Private, in a personal account | Not possible, because GitHub lets everybody you invite write | Invite to both |

GitHub's free plan is enough for all three. The app always creates the tickets repository as a private one, and doesn't connect to a public one.

> [!CAUTION]
> **Making the settings repository public can't be undone.** Everybody on the internet can then read the names of projects, columns and fields, the options that admins add to fields, the names, goals and dates of sprints, the GitHub names of the admins, and the address of the tickets repository. You can make it private again on GitHub, but that doesn't take back what others copied in the meantime, including older versions.

Regular users can write to the whole tickets repository. Without the app, they could change any ticket or comment, write under another name, or erase the history. If you can't risk that, keep your own copy of the tickets repository.

Everybody connects with their own token. It must be a classic token for people who were invited to a repository of a personal account, because GitHub doesn't support fine-grained tokens for them.

## When several users edit the same ticket

- Changes to different fields are combined.
- If two users change the same field, the first one to save wins. For the second one **nothing** is saved, including the other fields.
- The app marks every field that was changed but not saved, and every conflicting field. A conflicting field must be refreshed before saving. The user's own text stays visible below it until they save.

The app reads and writes the files with the Git protocol, and Git only accepts a commit that is based on the newest version of the branch. If somebody else saved first, the app compares the fields again with the newer version.

## Files in the repositories

Everything is on the default branches, which must not be protected against direct pushes. Every value is its own small file, for example:

```
Settings repository
  repo-tickets.txt                        marks the repository as created by this app
  tickets-repository.txt                  address of the tickets repository
  projects/app/name
  projects/app/columns/<id>/name
  projects/app/sprints/<id>/goal
  projects/app/fields/<id>/type           definition of an added field

Tickets repository
  repo-tickets.txt
  projects/app/tickets/app-1/status
  projects/app/tickets/app-1/fields/<id>  value of an added field
  projects/app/tickets/app-1/comments/<time>_<user>
```

The first line of every file in `projects/` is a hash of the rest. It makes Git report a conflict when two different changes to one file are merged, and it reveals changes made without the app.

**Editing these files by hand isn't supported.** The app treats such a change as damage: it shows a warning, and you can enter the right value again. If you don't, the next save of the same ticket or project accepts the changed value. The app doesn't look for older values, but Git's history still has them.

[DESIGN.md](DESIGN.md) describes the format and all rules in detail.

## Build and install

You need JDK 17 or newer and the Android SDK (API 37). The easiest way is to open the project in [Android Studio](https://developer.android.com/studio) (Rabbit 2, 2026.2.2, or newer) and press **Run**.

From the command line, set `ANDROID_HOME` to your Android SDK folder, connect a device with USB debugging enabled, and run:

```bash
git clone https://github.com/shja88/RepoTickets.git
cd RepoTickets
sh ./gradlew installDebug
```

On Windows, use `gradlew.bat installDebug` for the last step.

To only build the APK, run `assembleDebug` instead. The result is in `app/build/outputs/apk/debug/`.

## Tests

Unit tests, no device needed. Some of them run Git, so it must be installed:

```bash
sh ./gradlew testDebugUnitTest
```

On-device tests, with an emulator or a device connected:

```bash
sh ./gradlew connectedDebugAndroidTest
```

The on-device tests run on every connected device. They clear the app's settings and uninstall the app when they finish, so use an emulator. All tests use a fake GitHub server, so they need no token. They expect the device to be in English.

## Contributing

Contributions are welcome. Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

## Built with

Kotlin, AndroidX (including Jetpack Compose), kotlinx.serialization and [OkHttp](https://github.com/square/okhttp).

## License

Copyright (C) 2026 Shalom Jamil

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the [LICENSE](LICENSE) file for details.

SPDX-License-Identifier: GPL-3.0-or-later
