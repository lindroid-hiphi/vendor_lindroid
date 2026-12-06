# Lindroid Two-Way Android Contacts <-> KDE vCard Bridge (`lindroid-contacts-sync`)

Synchronizes contacts bidirectionally between Android `ContactsContract` (`GET_CONTACTS` / `UPSERT_CONTACT` on `/lindroid/telephony_socket`) and KDE Akonadi / Kontact / KAddressBook (`~/.local/share/contacts/*.vcf`).

## Install & Usage

1. Install the sync script and user systemd timer inside the container:
   ```bash
   install -Dm755 lindroid-contacts-sync /usr/local/bin/lindroid-contacts-sync
   install -Dm644 lindroid-contacts-sync.service /etc/systemd/user/lindroid-contacts-sync.service
   install -Dm644 lindroid-contacts-sync.timer /etc/systemd/user/lindroid-contacts-sync.timer
   systemctl --global enable lindroid-contacts-sync.timer
   ```
2. Run an immediate sync:
   ```bash
   lindroid-contacts-sync
   ```

## Notes

- Requires `GET_CONTACTS` and `UPSERT_CONTACT` in `TelephonySocketServer` (`org.lindroid.ui`) plus `READ_CONTACTS` / `WRITE_CONTACTS`.
- New or edited `.vcf` files in `~/.local/share/contacts/` are pushed to Android automatically on each timer tick.
