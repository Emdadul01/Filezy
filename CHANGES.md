# Changes (v1.5)
- New: PDF, Word, Excel, PowerPoint, disk image, binary, database, font, audio and video files have new icons.
- New: code, JSON, Markdown and text files have their own icons (code files show the language name).
- New: archive files have a zipper icon that shows their format (ZIP, 7Z, RAR, TAR, GZ and more).
- Fix: forward, backward and the seek bar in the video / audio player now go to the exact position.
- Fix: video editor preview no longer freezes at high speed (3x, 4x, and fast 4K or 60 fps video) and keeps the
  sound.
- Fix: sped up videos are exported with a normal frame rate.
- Fix: video export no longer fails with 4K videos (the preview now frees the video decoder first).
- Fix: when the video export fails it tries again with safe settings, and a failed export shows where it failed, with
  a Copy button.
- Fix: in the text tool a tap pauses the video again; dragging the cut handles no longer triggers "back".
- Fix: removing sound or text and resetting adjust now count as changes before closing the editor.
- Fix: the player continues from the same place after you leave the app and come back.
- New: copy and move show percent, size done, speed and time left.
- New: video editor (open a video, tap the Edit icon): cut, speed, volume, reverse, extract audio, add sound, text,
  aspect ratio, adjust and filters. Export runs in the background.
- New: photo editor in the image viewer (tap the Edit icon): crop, rotate, flip and straighten.
- New: draw on photos with pen, marker, arrows, square, circle, triangle, star, text and pixelate; shapes can be moved, resized and turned.
- New: free edit and distort, photo filters and adjustments such as brightness, contrast, saturation and sharpen.
- Fix: photos stored mirrored by the camera are now shown the right way round.

# Changes (v1.4)
- Fix: renaming opens the keyboard with the name selected (without the extension).
- Fix: changing only upper or lower case in a name works, and OK without a change no longer says "already exists".
- Fix: "Replace" when pasting a file into its own folder with root no longer deletes it.
- Fix: replacing files and folders keeps the old one until the new one is complete (paste, extract, folder compare).
- Fix: GitHub mirror push no longer deletes repository files that are ignored or could not be read on the phone.
- Fix: restoring app data checks the backup first and puts the old data back if unpacking fails.
- Fix: Drive backup says when something could not be read, and then keeps all older backups.
- Fix: compressing stops with an error when a folder cannot be read, so "delete sources" cannot remove unsaved files.
- Fix: unsaved editor text is kept when the file was changed outside; you choose which version to use.
- Fix: long root copies and moves are no longer reported as failed after 10 minutes.
- New: tapping an APKS, XAPK or APKM file opens an install screen with the app icon and progress.
- Fix: saving a file in the editor no longer leaves it half written when storage is full or the app stops.
- Fix: the editor asks before overwriting a file that was changed outside it.
- Fix: duplicate delete checks again that a kept copy is still there and unchanged.
- Fix: editors no longer freeze while waiting for root, and temporary root copies are cleaned up.
- Fix: automation rules skip files with an unknown date and protect the top folder of SD cards and USB drives.
- Fix: junk cleaner shows scan errors and keeps its state when the screen rotates.
- Fix: a root folder that cannot be read now shows the reason, and root is asked again when you open it.
- Fix: possible crashes on the Drive backup screen, APK bundle install and renaming to very long names.

# Changes (v1.3)
- New: ZIP and other archives now show files and folders whose names start with ".".
- Changes: CI builds are shown as 1.3-dev1, 1.3-dev2 ... instead of a long build number.
- Changes: making a release removes the CI builds of that version.
- Fix: no "Update check failed" message when there is no CI build and the app is up to date.
- Fix: GitHub builds stop with an error instead of using a random signing key.

# Changes (v1.2)
- New: crash report with a Copy button on the next start.
- New: open-source licenses and privacy policy in Settings > About.
- Fix: new GitHub sign-in client ID.

# Changes (v1.1)
- Changes: new private signing key. Uninstall the old app once before installing.
- New: CI builds are numbered 1.1-dev1, 1.1-dev2 and so on.
- Fix: search bar opens smoothly from the search icon, and faster app start.
- New: sliding theme switch, theme fade and more animations.
- Fix: with update type CI, a Release with a higher version is now offered too.
- New: background update check (about every 6 hours and after a restart) with an "update available" notification.
- New: a "new version available" bar at the top of the app; tap it to see the changes and update.

# Changes (v1.0)
- File size now shows under the name in the Compact list too.
- Information: a small unit pill on the Size line (Auto, Bytes, KB, MB, GB); the choice is remembered.
- New app icon (Obsidian Gold): a sharp vector adaptive icon, with a themed icon for Android 13+.
- Completely new design: one flat look (no gradients) with a light and a dark version, Manrope for the interface and
  JetBrains Mono for paths and file details.
- The old interface styles (Calm, Bold, Pro, ZArchiver) and the "Interface style", "Toolbar color", "Folder color" and
  floating button settings are removed.
- New bottom bar: Home, Files, Create (+), Transfer, Tools.
- New Home screen: storage card, file type categories and recent files.
- New Files screen: type chips, path bar, folder tiles and file cards; new selection bar and file actions sheet.
- New archive is now a full screen. New Transfer and Tools screens.
- Restyled Settings (with a System / Light / Dark switch), Junk cleaner, APK manager and the text editor bars.

# Changes (v0.27)
- Updates from GitHub (Settings > Updates): Filezy checks for a newer version when it opens (at most every 6 hours, can be
  switched off) and has "Check for updates now". Update type: Release (GitHub Releases) or CI (the newest build of
  "Build Filezy CI"). Neither needs a GitHub login. It downloads the .apk and starts the installer.
- "Build Filezy CI" now runs on every push and keeps the newest main-branch build on a rolling "Filezy CI build"
  pre-release (tag ci-latest), which is what the CI update type reads. It is never marked as the latest release.
- "Build Filezy" is now run by hand only (debug, release or both). Its APKs, and those of "Build Filezy CI", are plain
  .apk downloads (no .zip around them), named Filezy-<version>-<type>-<build>.apk.
- "Make Release" asks for a description that is shown on the release page.
- Fix: in Information > Checksums the keyboard did not open to paste a checksum to compare.
- Settings > About shows the real version.
- New update screen: installed version -> new version, how many new / fixed / changed items, and a timeline with a card for
  each build. A CI build lists ONLY what changed in that build (the commits pushed since the previous CI build, sorted into
  New / Fixes / Changes); if you skipped builds you see each of them. A release shows its description and its section of
  CHANGES.md. Buttons: GitHub (opens the release page) and Download.
- The update check reads the normal GitHub pages first, so it works on shared networks where the GitHub API limit is already used up; the API (with your GitHub login when you have one) is only the fallback.
- Fix: ZIP password recovery could reject the correct password on a large (around 1GB+) password-protected archive even
  when the password was typed in directly, while a small archive worked fine. Two separate bugs caused this: (1) the
  quick pre-check this uses for most ZIP entries assumed every archiver reliably fills in one particular header field for
  large, streamed entries, which is not true of every ZIP tool, so that check could fail for the right password 100% of
  the time on such an entry; (2) the final confirmation treated a stored checksum of 0 as a mismatch instead of the "not
  recorded" placeholder it actually is for some entries. Both now fall back correctly instead of reporting "wrong
  password". Also hardened against the device running low on memory partway through a large check (now retried, and
  reported honestly as "not every password could be tested" instead of a false "not found") and a one-off read error is
  now retried once instead of being treated as a wrong password.

# Changes (v0.26)
- Builds and releases now run on GitHub Actions: "Build Filezy CI" (compile check), "Build Filezy" (APK as a download) and
  "Make Release" (publishes the latest version from this file as a GitHub Release with a signed APK).

# Fix (v0.25)
- GitHub push: every file is now uploaded as a blob (exact bytes) instead of inline text, because GitHub stored every
  inline file differently and the push had to re-upload all of them. The re-upload step now shows a file counter.

# Fix (v0.24)
- GitHub push no longer stops with "GitHub stored different content for ...". When GitHub does not keep an inline text
  file byte-for-byte, Filezy now uploads exactly those files again as blobs and carries on instead of cancelling the push.

# Changes (v0.23)
- "Push folder to GitHub" (Tools menu, and the folder menu) now opens the PROJECT LIST first: tap a project to push it,
  "New project" to add one, the menu renames or deletes. Opened from a folder, the projects of that folder come first, a new
  project starts with that folder already chosen, and "Push this folder once" skips saving.

# Fix (v0.22)
- The root .gitignore and the "Android / Gradle" preset no longer ignore *.keystore / *.jks, because app/filezy-debug.keystore
  is committed on purpose (the build fails with "Keystore file ... not found" without it).

# Changes (v0.20) - GitHub push, professional upgrade
- PROJECTS: save a name + folder + repository (+ branch, sub-folder, mode) once, for example "apk build" or "filezy".
  Push screen > Projects: tap a project and everything is filled in and "Check changes" starts. "New project" asks name,
  folder, repository one after the other; "Save" stores what is on the screen; the menu renames or deletes. Opening the
  push screen from a folder that belongs to a project selects that project. Each project keeps its own ignore rules.
- Repository list is now a searchable sheet of cards: name, private / public / archived badge, description, language,
  stars, last push, default branch and the folder that was pushed to it last time. Filter chips (All, Private, Public,
  Mine, Forks), sort (recent / A-Z), refresh, and "New repository" (with description).
- Tap a repository: Filezy brings back its last folder, branch, sub-folder and mode, then asks which folder to push.
- New step "What to push": checklist of the folders and files in the chosen folder (unchecked = not pushed, tap the
  arrow to look inside), .gitignore support (all .gitignore files in the folder tree, git rules: *, **, ?, [a-z], !, dir/,
  /anchored), own rules with ready-made lists (Android / Gradle, Node.js, Python, Java, Logs, Secrets, OS files) and
  "Save as .gitignore" into the folder. System junk (.DS_Store, Thumbs.db ...) can be skipped.
- Check changes shows how many items the rules left out and why (View file list: "x path <- rule").
- Warning for files that look like passwords / keys (.env, *.jks, *.pem, id_rsa ...) with one tap to leave them out;
  warning for files over 50 MB.
- Branch picker (list of the repository's branches, or type a new one).
- The commit message is filled in from the changes (Add 3, update 2 file(s) via Filezy) unless you wrote your own.
- Push history (History button): repository, branch, time, files, commit; tap to open the commit on GitHub.

# Changes (v0.19)
- Files are recognised by their content, not only their name: .mcaddon / .mcpack / .mcworld / .mctemplate (and any
  other unknown name) that are really ZIP / 7z / RAR / gz / tar ... get the archive icon and the View / Extract menu; the
  same for PNG, JPEG, MP3, PDF, SQLite, dex ... with a wrong or missing extension. Names with a known extension and split
  parts (.001) are left alone. Results are cached (path + size + date).
- New NBT editor (Minecraft level.dat Bedrock and Java, servers.dat, .mcstructure ...): tree of all tags, "Common settings"
  on top (name, game mode, difficulty, cheats, keep inventory, seed, spawn ...), on/off switches, add / rename / duplicate /
  delete, search. Saving keeps a .bak copy of the original the first time. Works in root folders too.

# Changes in this build (ZArchiver interface style)

## New interface style "ZArchiver" (default; Settings > Interface > Interface style)
- Colors, sizes and layouts taken from ZArchiver's own resources: bar = system_accent2_800, list = system_neutral1_900,
  buttons = system_accent1_400 (Android 12+ follows the wallpaper; older Android uses the same palette as fixed colors).
  Folders opened through root get ZArchiver's rust-red bar (#8E2809).
- Top bar: back arrow, folder name (22sp) over its parent path (17sp, with the small drop-down arrow), search, view mode, menu.
  No path strip under the bar.
- Rows: ZArchiver's detailed / compact / grid rows (53dp, 18sp name, small "N items" / size and date line, "<DIR>" when the
  count is unknown, sizes as "125.06KB", dates as "10/29/26"). ZArchiver's own file and folder icons (with the white badge on
  Android, DCIM, Download, Movies, Music, Pictures ...).
- Search: tap the magnifier; field with "Search" hint, X, and the filter chips (subfolders, APK, Archive, Audio, Document,
  Image, Video) in ZArchiver's colors.
- View button: the "View" (Detailed / Compact / Grid / Hidden) and "Sort" (Name / Size / Date / Type / Desc) pop-up.
- Overflow menu: Multi-select, Create >, Settings, About, Exit. Extra entries kept from Filezy: Tools (after Settings), and
  Git clone / Compress inside Create (the floating + now has only folder, archive, file like ZArchiver).
- Floating +: 56dp button, 46dp small buttons.
- The old styles (Calm, Bold, Pro) are still in the list.

# Changes in this build (v0.10)

## Browsing limits without root
- Without root access you can no longer go above the internal storage (/storage/emulated/0): no ".." entry, no up arrow, the
  back button and the path bar stop there. SD cards and USB drives work the same way (their top folder is the limit).
- The ROOT entry of the location dropdown is off by default and is only shown when root access is on AND "Show ROOT in
  locations" is switched on (Settings > Root). Folder picker and the two-pane screen follow the same rule.

## Git clone (floating + button)
- New button at the top of the floating + menu. Asks for the repository address and an optional folder name.
- Works like `git clone https://example.com/gg.git MyGit`: the folder `MyGit` is created in the open folder and the
  whole repository (with history and `.git`) goes inside. Empty name = repository name (like the terminal does).
- Private repositories: if the server asks for a login, Filezy asks for user name + token and tries again.
  When you are signed in to GitHub in Filezy, github.com addresses use that sign-in automatically.
- Shows progress in the task list, can be cancelled; a failed or cancelled clone removes the half-made folder.
- A copied repository address is put into the box automatically.
- Not supported: ssh:// addresses, Git LFS files (stay as pointer files), submodules (left empty).
- Library: JGit 5.13.3 (added in app/build.gradle.kts).

## APK LookUp
- Long-press an APK > "APK LookUp": browse it like a ZIP (classes.dex, resources, lib/ ...).
- classes.dex opens in a DEX viewer (version, class / method / field counts, searchable class list with details).
- AndroidManifest.xml and the other compiled xml files are decoded back to readable text.

## Local HTTP server + website hosting
- Tools > Local HTTP server: pick a folder and a port, press Start. Open the shown address in a PC browser (same Wi-Fi):
  file list with downloads, video seeking works, folder with index.html shows as a website.
- Safe by default: only this phone until "Open to other devices on this Wi-Fi" is switched on; optional password; nothing outside
  the chosen folder can be reached; keeps running in the background with a notification and a Stop button.
- Long-press a folder that holds a website (index.html, or .html next to .js / .css) > "Host as website": starts the server
  and shows the site inside Filezy (WebView). The option only appears on folders that look like a website.

## Rule based automation (Tools > Automation rules)
- Rules: folder (+ subfolders), file kind (images, videos, screenshots, documents, APK, own extensions), name contains,
  older than N days, bigger than N MB -> delete / move / copy. Presets: "delete downloads older than 30 days",
  "move screenshots / photos / videos to a folder".
- Runs by itself (every hour ... every week) and with "Run all rules now". Preview shows what a rule would do; a new delete rule
  is previewed before it stays on. The storage root and Android/ are refused, hidden files are never touched.

## Google Drive: back up when a folder changes
- Backup screen > tap a folder > "Back up automatically when it changes". Any new / changed / moved / deleted file or folder
  anywhere inside starts a backup of that folder ~90 s after the changes stop (min. 5 min between backups).
- Live while the small "watching" notification is shown; a job also checks about every 15 minutes (reboot, killed service).
  Wi-Fi only / charging settings of the normal backup apply.

## Long-press menu
- "Share | Share via Wi-Fi Direct" are now side by side in one row. Share also works for folders (packed as a ZIP first).

## Damaged archives
- Long-press an archive > "Repair / extract damaged...": "Extract what can be read" (ZIP, 7z, RAR, TAR.*, GZ/BZ2/XZ)
  into "<name> (recovered)", and for ZIP "Repair" = a new valid "<name>_repaired.zip" with everything that could be recovered.
  ZIPs are read entry by entry from the local headers, so a lost end / central directory (interrupted download) is no problem.
- When opening or extracting fails because the archive looks damaged, Filezy offers this automatically.

## SD card and USB (OTG)
- SD cards and USB drives that Android mounts are listed in the places menu with free space (and "read-only" when so), appear
  and disappear live (message "... connected" with an Open button), and Filezy leaves a drive that is removed.
- Safe eject (eject button next to the drive in the places menu): checks that no task is running, lets go of the drive,
  writes everything out (sync), then unmounts it with root, or opens the system storage screen where Android's own eject button
  is (Android does not let normal apps unmount a drive).
- Read and write needs "All files access" (Android 11+). Drives whose file system the phone itself cannot mount are not shown.

## Default sign-in IDs
- Google Drive client ID and GitHub client ID are now built in, so no setup is needed.

---

## Earlier changes

## Text editor (new engine)
- `editor/` package: own text buffer, undo, keyboard (IME) logic, incremental highlighter, auto language detection.
- `CodeEditorView`: custom view, only draws visible lines. 400 KB opens instantly; files up to 16 MB are editable.
- Language: by file name, shebang, then by content (also for .txt). Status bar shows it, tap to change manually.
- Find/replace with regex / whole word / case, go to line, comment toggle, symbol bar, line-ending switch,
  pinch zoom, fast scroller, selection handles, hardware keyboard shortcuts, unsaved-change recovery.
- Old editor is kept as `ClassicEditorActivity` (Settings > Viewers and editor > "Editor: classic engine").

## List smoothness
- Folder listing + sorting runs on a background thread; folder item counts load lazily.
- `FileAdapter`: listeners created once, no per-bind layout changes, cached strings, partial rebinds.
- `IconLoader`: newest-first queue, cancels recycled rows, background priority. Glide thumbs decode at icon size.
- No disk calls (`canRead`, `list()`) on the UI thread while binding rows.
- Highest screen refresh rate requested (Settings > "Smooth display").

## Later changes
- Compress dialog: archive format and compression level are side by side (ZArchiver style).
- Text editor menu: "Language" renamed to "Syntax".
- Update without uninstalling: all builds are now signed with a fixed key (app/filezy-debug.keystore) and versionCode increases with every GitHub Actions run. NOTE: the first install of this version still needs one uninstall, because the old builds were signed with a different (random) key.

## Homepage (Settings > General > Homepage)
- New setting: Single page / Two panes side by side / Two panes top and bottom / Two pages swipe left-right. When a two-list homepage is chosen the app opens in it on every start (it is no longer a temporary Tools entry; "Dual pane" was removed from Tools). Back from it closes the app. The same choice is under the 3-dot menu "Homepage" of that screen ("Single page" there returns to the normal list).
- Swipe homepage: the normal file screen with two pages (left list / right list) in a native ViewPager2. Toolbar, location pill, search, menu, path bar, rows, floating +, selection bar, paste bar, tools and pull-to-refresh are exactly the single-page ones (one implementation, shared); only the list area exists twice. Copy / cut on one page, swipe, paste on the other. The last folder of each page is remembered. The "dual pane" screen now only does side by side / top and bottom.
- The two-list screen got a Tools menu entry (Junk cleaner, Compare the two panes, APK manager, Duplicate finder, Wi-Fi Direct) and a Compress action (More menu and the archive FAB).
- Pull down to refresh: home list, both panes, APK manager, Junk cleaner, Duplicate finder, Folder compare.

## Paste: "already exists" dialog (ZArchiver style)
- Copy / cut / paste (single list, swipe homepage, dual pane buttons and drag & drop) no longer silently creates `name (1)`. When the destination already has an item with the same name, an "Overwrite file?" / "Overwrite folder?" dialog shows the existing item and the new one (size or item count, last modification) with **Cancel / Rename / Skip / Replace** and **Apply to all files**.
  - Replace: a file is replaced by a safe copy (temp file first, so a failed copy keeps the old file); a folder onto a folder is merged (same names overwritten, other files kept). Works with ROOT paths too.
  - Rename: adds ` (1)`, ` (2)`... like before. Skip: leaves that item out. Cancel: nothing is pasted and the clipboard is kept.
  - Pasting a copy into the folder it came from still just creates `name (1)` (no dialog, the file is never replaced by itself).
- Switch: Settings > General > Overwrite confirmation. Off = old behaviour (always ` (1)`).
- New file `PasteConflicts.kt`; the copy/move job is shared by `MainActivity.paste()` and the dual pane via `FileTransfer.transfer()`.

## GitHub push (Tools > Push folder to GitHub, or long-press a folder > Push to GitHub)
- Sign in with GitHub (device flow: the app shows a code, you approve it on github.com) or paste a personal access token. The token is stored encrypted with an Android Keystore key. Device flow needs the Client ID of a free GitHub OAuth App with "Enable Device Flow" ticked; the app asks for it the first time (or put it in `GitHubAuth.DEFAULT_CLIENT_ID`).
- Choose any folder, then a repository (list of your repositories with write access, search box, or create a new one), an optional branch (a new branch name is created from the default branch) and an optional folder inside the repository.
- Two modes: **Add and update only** (new files added, same-name files replaced, nothing deleted) and **Replace everything (mirror)** (the repository, or the chosen sub-folder of it, becomes identical to your folder; files only in the repository are deleted; history keeps them).
- "Check changes" compares the folder with GitHub first and shows the target (repository / branch / folder), counts of new, changed, unchanged and deleted files and the full file list. Nothing is sent until you confirm.
- Everything goes in ONE commit (blobs, tree, commit, then the branch moves). Unchanged files are detected by git hash and are not uploaded again. `.git` folders, symlinks and files over 100 MB are skipped and listed. Empty folders cannot exist in git and are not pushed. Empty repositories are started automatically.
- Code: `github/` (MiniJson, GitHubApi, GitHubPush, GitHubAuth, TokenStore) and `GitHubPushActivity`. The push runs in a foreground service with a notification (Cancel button), so it continues when you leave the screen or the app.
- Speed: small text files (up to 256 KB, valid UTF-8) are sent inside the tree request, so 200 text files need about 9 requests instead of 200; other files (images, binaries, big files) are uploaded 4 at a time; connections are reused instead of a new TLS handshake per file. Before the branch moves, the app asks GitHub for the new tree and checks every inline file got exactly the same content (same git hash); on a mismatch it stops and the branch stays untouched.

## Archive view: copy reuses the viewed file
- When a file inside an archive was already unpacked to view it, "Copy" now takes that temporary file instead of unpacking the entry again (and viewing the same entry twice also unpacks it only once). The reused file counts only while it is unchanged; a file that was edited after opening is unpacked again from the archive. Folders and files not viewed yet are unpacked as before. Files waiting on the clipboard are kept when another archive is opened.

## Archive view: one unpacking for view, copy, share and install
- A file unpacked for viewing is now kept for the whole run of the app and reused by View, Open with, Share, Copy and the new **Install** action (APK, XAPK, APKS, APKM inside an archive). Leaving the archive and opening it again no longer throws the unpacked files away; they are dropped only when another archive is opened, when this archive file changes, when the cache passes 1 GB (oldest first) or at the next start of the app. Files waiting on the clipboard are never dropped.
- A file edited after it was unpacked is still unpacked again from the archive on Copy / Install, so a stale copy is never used.

## ZArchiver style copy out of an archive, faster copy / delete / unpack
- **Copy inside an archive no longer unpacks anything.** The selection waits on the clipboard ("N item(s) ready to copy") and **Paste** unpacks it straight into the folder that is open, in ONE pass over the archive (a 2 GB ZIP is read once, no temporary copy, no second copy step). The "already exists" dialog (Replace / Rename / Skip) works for it too; renamed items are unpacked next to the target and renamed, still without a second copy. A file that was already unpacked for viewing is copied from that file instead. Pasting into a ZIP works as before (the selection is unpacked to a temporary folder only for that).
  - New file `ArcPaste.kt`; `MainActivity.arcCopyEntries / pasteFromArchive / enqueueArcPaste`. A password is asked at paste time if needed.
- **Copy** (`FileOps.copy`): the kernel copies file to file in 8 MB pieces (sendfile) instead of moving every byte through the app in 64 KB pieces; plain read/write with a 1 MB buffer is the fallback. Progress / pause / cancel still work between pieces.
- **Copy start**: the total size for the percent is counted in the background, the copy starts at once (a big folder used to wait for a full scan first).
- **Delete** (`FileOps.delete`): a file is now ONE system call (unlink); only folders that are not empty are listed. Before: folder check + link check + listing for every item.
- **Size / properties scans** use one `lstat` per item instead of three calls.
- **Unpacking**: selecting many items is a hash lookup per archive entry instead of a scan of the whole selection (was slow for "select all" in a big archive); the path safety check is done on the name instead of resolving the real path for every file; 256 KB buffers.

## Interface styles (Settings > Interface > Interface style)
- Three new complete looks, switchable at any time, each with a light and a dark version: **Calm** (soft lavender page, rounded floating cards, tonal icon tiles, chip-style path bar), **Bold** (deep green header with rounded bottom edge, colored file-type tiles, coral round button, pill chips) and **Pro** (flat graphite and cobalt, thin dividers, compact rows with condensed details, more files per screen). The old look is gone; Calm is the default.
- Built from theme overlays (`UiCalm` / `UiBold` / `UiPro` in `values/ui_styles.xml` and `values-night/ui_styles.xml`) with new `fz*` attributes (`attrs.xml`), so every screen picks up colors, corners and bars without per-screen code. File rows and grid cells have a layout per style (`item_file_calm/bold/pro`, `item_file_grid_*`), chosen through a theme attribute in `FileAdapter`.
- Changed: `Prefs.uiStyle`, `Appearance` (applies the overlay first), `SettingsSchema` ("Interface style" first on the Interface page; toolbar color option "From interface style"), `FileAdapter` (style layouts, card selection state, dense Pro sizing), `ExtIconDrawable` / `FileIcons` (tile icons in Bold), `MainActivity.pathText` (chip background), new drawables `bg_hdr_*`, `bg_bar_*`, `bg_path_*`, `bg_crumb_*`, `divider_*`, `row_fill_*`, `bg_row_*`, `bg_tile_*`.
- Not compiled or run on a device yet: check the three styles in light and dark after the first build.

## Google Drive backup (Tools > Google Drive backup)
- **Add a Google account**, choose one or more folders, choose how often (off / every 1, 3, 6, 12, 24 hours / 2 days / week), and the app backs them up by itself. Everything inside a chosen folder (subfolders too) is packed into one ZIP and uploaded to a folder "Filezy Backups" on your Drive. The screen also lists every backup on Drive (name, size, date, folder) and can **Restore** or **Delete** each one. **Back up now** (all folders, or a single folder from its row) runs at once in the background with a notification and a Cancel button.
- Options: Wi-Fi only, only while charging, how many backups to keep per folder (newest 1 / 3 / 5 / 10 / 20 / all; older ones are deleted from Drive after a good upload), skip when nothing changed since the last backup (checked from file count, total size and newest change time), notify when finished (failures are always shown).
- Restore: into the original folder or any folder you pick. Choose "Replace files that already exist" or "Keep existing files, add only the missing ones". The ZIP is streamed from Drive straight into the folder (no big temporary file); a file that is replaced is written under a temporary name first, so a failed restore keeps the old file. Paths in the ZIP are checked so nothing can be written outside the chosen folder.
- Upload: resumable protocol in 8 MB pieces, retried with waiting after network errors. A backup that was stopped (no network, system time limit, app closed) continues where it stopped on the next run instead of starting again. Already compressed files (photos, videos, archives, apk...) are stored without recompressing.
- Automatic part: one periodic system job (JobScheduler) that survives reboot; it needs the network (Wi-Fi if chosen) and a battery that is not low.
- Sign-in is the Google OAuth browser flow (PKCE), no password in the app and no Google library. Only the narrow `drive.file` permission is used: Filezy sees only the files it created itself. The permanent sign-in is kept encrypted with an Android Keystore key.
- **One-time setup (Google needs your own app registration, free):** the app shows these steps and the values to copy under Tools > Google Drive backup > menu > "Google setup":
  1. console.cloud.google.com: create a project. APIs and Services > Library: enable "Google Drive API".
  2. OAuth consent screen: type External, add your Google address as a test user, then press **Publish app**. (If it stays in "Testing", Google ends the sign-in after 7 days and automatic backups stop. `drive.file` needs no Google review.)
  3. Credentials > Create credentials > OAuth client ID > type **Android**: package name `com.filezy.app`, SHA-1 `76:8A:3B:F7:22:2E:70:5A:20:F4:2F:86:FF:D0:6B:1A:7C:C8:25:BC` (the key in `app/filezy-debug.keystore`, used by every build). In its Advanced settings turn on **Enable custom URI scheme**.
  4. Paste the Client ID (ends with `.apps.googleusercontent.com`) into the app. Or put it in `GoogleAuth.DEFAULT_CLIENT_ID` to skip that question.
- Code: `drive/` (GoogleAuth, DriveTokenStore, DriveApi, BackupEngine), `DriveBackupRunner` (+ notifier), `DriveBackupService`, `DriveBackupScheduler` + `DriveBackupJobService`, `DriveBackupActivity`. New permission: RECEIVE_BOOT_COMPLETED (so the schedule survives a restart).
- Limits: a scheduled run is stopped by Android after about 10 minutes; the upload then continues on the next run, but a very big folder whose ZIP is not finished in that time is packed again. "Back up now" runs in a foreground service without such a limit. Sign-in and unfinished-upload data are excluded from Android auto backup.
- Not compiled or run on a device yet. Please test: sign in, Back up now with a small folder, check the file on Drive, restore it, then set a short interval and watch one automatic run.
