# Misal Scanner

Offline document scanner for Android, built around office files.

**Scanning**
- Automatic capture, edge detection, crop and filters (Google ML Kit document scanner)
- Import or receive images and PDFs from other apps (for example WhatsApp)
- ID card on one sheet (front and back)
- QR and bar code scanner

**Cleaning up pages**
- Crop with four draggable corners, with automatic edge finding; the page is straightened
- Filters: Auto, Magic colour (removes shadows), Clean B&W, Grey, Lighten, Sharpen, brightness and contrast
- Mark up with pen, highlighter, typed text or Black out (to hide private details)
- Signature, watermark, stamp, page numbers
- Pinch to zoom

**Sharing**
- Searchable PDF with a size limit and optional password, JPG, PNG, ZIP, Word or text; save to the phone or print
- Search inside the text of every page; copy the text of one page or the whole document

**Office filing**
- Type, village, tehsil, khasra, case number and parties; sort and search
- Pending-action dates with calendar reminders; document register for Excel
- Select several documents to share as one PDF, join, change type or delete

**Safety**
- App lock with the phone PIN or fingerprint
- Option to hide pages in screenshots and the recent-apps screen
- Trash keeps deleted documents for 30 days
- Backup and restore

Text reading covers printed English (Latin script). Urdu and handwriting are not read.

## Install
Open **Releases**, download `MisalScanner.apk` from the newest build and open it on the phone.
The first scan and the first QR scan need internet once, so Google Play services can download the scanner.

## Updating
Each build is signed with a fresh temporary key, so Android will not install a new build over an old one.
Before updating: Menu, Back up to phone, uninstall, install the new build, then Menu, Restore a backup.
