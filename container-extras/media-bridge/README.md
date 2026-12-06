# Lindroid Android Media Session MPRIS2 Bridge (`lindroid-mpris.py`)

Exposes active Android `MediaSessionManager` playback metadata and transport controls (`play`, `pause`, `playpause`, `next`, `previous`, `stop`) over `/lindroid/media_socket` (`MediaSocketServer`) and registers `org.mpris.MediaPlayer2.lindroid` on the KDE Plasma session D-Bus.

## Dependencies

- `python3-dbus`, `python3-gi`

## Install & Usage

1. Install the CLI wrapper, MPRIS2 daemon, and user systemd unit inside the container:
   ```bash
   install -Dm755 lindroid-media /usr/local/bin/lindroid-media
   install -Dm755 lindroid-mpris.py /usr/local/bin/lindroid-mpris.py
   install -Dm644 lindroid-mpris.service /etc/systemd/user/lindroid-mpris.service
   systemctl --global enable lindroid-mpris.service
   ```
2. Query or control active Android playback from CLI or KDE's Media Player tray widget:
   ```bash
   lindroid-media status
   lindroid-media playpause
   ```

## Notes

- Requires `MediaSocketServer` in `org.lindroid.ui` and `LindroidNotificationListener` enabled in Android Notification Access settings.
