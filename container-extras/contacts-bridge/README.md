# Lindroid Android Contacts -> KDE vCard Bridge (`lindroid-contacts-sync`)

Queries Android contacts (`GET_CONTACTS`) from `TelephonySocketServer` over `/lindroid/telephony_socket` and writes vCard 3.0 (`.vcf`) files into `~/.local/share/contacts/` for KDE Akonadi / Kontact / KAddressBook.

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

- Requires `GET_CONTACTS` support in `TelephonySocketServer` (`org.lindroid.ui`) and `android.permission.READ_CONTACTS`.
- In Kontact / KAddressBook, ensure the **Personal Contacts** (`akonadi_contacts_resource`) address book points to `~/.local/share/contacts`.
