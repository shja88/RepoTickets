# Repo Tickets

A Jira-like ticket tracker for Android that uses a GitHub repository as its backend. There is no server: every user has their own GitHub token, and every save is a commit in the shared repository.

## Features

- Several projects in one repository, each with its own list of statuses
- Kanban board, sprints and backlog
- Epics, stories, tasks, bugs and subtasks
- Comments, and a history of who changed what
- Notifications about changes made by others, each kind can be turned on or off

## Requirements

Android 8.0 (API 26) or newer, up to Android 17 (API 37), and a GitHub account.

## Setup

1. Create a personal access token on github.com. A classic token needs the `repo` scope. A fine-grained token only works for repositories of your own account or your organization, and needs read and write access to Contents, and also to Administration if the app should create the repository.
2. Enter the token and the repository URL in the settings, and connect.

A missing repository is created as a private one. An existing repository must be empty or created by this app. To work together, invite the others to the repository on GitHub. They connect with their own tokens. These must be classic tokens if the repository belongs to a personal account, because GitHub doesn't support fine-grained tokens for invited collaborators.

## When several users edit the same ticket

- Changes to different fields are combined. Labels are combined one by one.
- If two users change the same field, the first one to save wins. For the second one **nothing** is saved, including the other fields.
- The app marks every field that was changed but not saved, and every conflicting field. A conflicting field must be refreshed before saving. The user's own text stays visible below it until then.

This works because GitHub only accepts a commit that is based on the newest version of the branch. If somebody else saved first, the app compares the fields again with the newer version.

## Files in the repository

Everything is on the default branch, which must not be protected against direct pushes.

```
git-tickets.json                        marks the repository as created by this app
projects/APP/project.json               name and statuses
projects/APP/tickets/APP-1.json
projects/APP/sprints/<id>.json
projects/APP/comments/APP-1/<id>.json
```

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

Unit tests, no device needed:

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

Kotlin, AndroidX (including Jetpack Compose and WorkManager), kotlinx.serialization and [OkHttp](https://github.com/square/okhttp).

## License

Copyright (C) 2026 Shalom Jamil

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the [LICENSE](LICENSE) file for details.

SPDX-License-Identifier: GPL-3.0-or-later
