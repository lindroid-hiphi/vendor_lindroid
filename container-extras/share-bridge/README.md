# Lindroid Bidirectional Share & Intent Bridge (`lindroid-share` / `lindroid-open`)

Bridges Android `ACTION_SEND` / `ACTION_VIEW` intents and `/data/lindroid/mnt/shared` between Android (`ShareSocketServer` + `ShareReceiverActivity`) and the Linux container over `/lindroid/share_socket`.

## Install & Usage

1. Install the CLI helpers and user systemd watcher inside the container:
   ```bash
   install -Dm755 lindroid-open /usr/local/bin/lindroid-open
   install -Dm755 lindroid-share /usr/local/bin/lindroid-share
   install -Dm755 lindroid-share-watch /usr/local/bin/lindroid-share-watch
   install -Dm644 lindroid-share-watch.service /etc/systemd/user/lindroid-share-watch.service
   mkdir -p /lindroid/shared && chmod 1777 /lindroid/shared
   systemctl --global enable lindroid-share-watch.service
   ```
2. **Container -> Android:**
   ```bash
   lindroid-open https://lineageos.org
   lindroid-share /path/to/file_or_text
   ```
3. **Android -> Container:** Tap **Share -> Lindroid** in any Android app; files land in `/lindroid/shared/` and `lindroid-share-watch` notifies KDE and launches `xdg-open`.

## Notes

- Requires `ShareSocketServer`, `ShareReceiverActivity`, and `FileProvider` (`org.lindroid.ui.fileprovider`) in `org.lindroid.ui`.
