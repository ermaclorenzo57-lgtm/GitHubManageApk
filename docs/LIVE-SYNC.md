# MaxRepo Godot Live Sync — feature branch candidate

This is a desktop-style GitHub snapshot workflow, not a native Git checkout. No relay, no custom MCP server, no API key for ChatGPT. MaxRepo uses its existing GitHub login; the AI workflow independently needs access to the same repository.

Studio → Godot Live Sync: choose a private repository with an initialized branch and an Android folder. Preview incoming, outgoing and conflicting files. Clone/pull writes reviewed files into the selected folder; push uploads reviewed local files in one non-forced Git commit. The application does not automatically write or push. Foreground update checks are optional.

Preview limits: 20 MiB per file, 5,000 files, 150 changes per operation, 256 MiB staged pull. Git LFS, native .git metadata, empty/uninitialized remote branches, submodules, symlinks, automatic merging and background sync are not supported. Hidden/cache, workflow and common credential paths are excluded. This is not a complete secret scanner. The existing token storage and HTTPS transport are reused.

Local pull uses a staged private recovery backup and post-write verification. SAF cannot guarantee atomic project-wide writes. A failed pull may require restoring or manually inspecting the backup. The UI requires clearing the previous pull backup before subsequent changes. Close Godot before applying changes and retain an independent backup. Use a disposable private test repository and a disposable local project first.

Testing: planner JVM tests added. CI and device validation are required; no production APK or release has been published. Existing package identity and signing are unchanged.

## File-manager copy mode
Incoming additions and updates are selected automatically. Conflicting files are not selected unless explicitly chosen. Local-only files and remote deletions are preserved. Copies keep the staged recovery backup and do not advance the baseline for skipped conflicts. Added regression tests for the potato fixture's conflict and generated UID file. Build and device results pending.

## ZIP snapshot mode
Downloads commit-pinned GitHub zipball (64 MiB compressed, 256 MiB expanded, 20 MiB/file), strips its enclosing directory, checks each permitted file against the Git tree and stages changed files privately before any destination write. Explicit confirmation replaces differing matching files including local edits, without deleting local-only files. ZIP traversal, duplicate paths, missing files, Git LFS and unsupported files fail closed. Successful backups auto-archive on the next update; unverified legacy or interrupted backups require review. History capped at ten archived backups; user may remove oldest or restore newest subject to hash checks. Unit tests added; Android and build tests pending. Production signing not changed.

## V4 active monitor and large ZIP mode
Five-second conditional branch checks in a user-started foreground dataSync service, visible notification and optional draggable overlay bubble opening MaxRepo. No boot autostart. Opt-in auto-approve copies safe incoming changes only, preserving local-only files, never deleting or pushing automatically; conflicts, recovery, account changes or errors stop monitoring. Save and close Godot before unattended writes; the app cannot detect unsaved editor buffers or restart Godot. Wi-Fi option pauses before download, but cannot guarantee the network does not change during transfer. Manual operations disabled during monitor session. ZIP streams to disk up to 1 GiB, up to 100 MiB per file and 2 GiB expanded/staging, still 5,000 files. Selective blob operations retain 20 MiB limit. Android 15 dataSync service runtime limits apply. Existing signing unchanged; debug build is not a signed production upgrade. CI and on-device validation pending.
