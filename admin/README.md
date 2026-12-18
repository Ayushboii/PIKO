# Piko admin panel

This static GitHub Contents API editor publishes public news, contributor cards, and announcement messages to the PIKO repository. The access token stays in the open browser tab and is sent only to GitHub's API.

## One-time setup

1. Create the public repository `AyushBoii/PIKO`, push this project to its `main` branch, and enable **Settings → Pages → Build and deployment → GitHub Actions**.
2. Create a persistent Android release keystore. Add its base64-encoded contents as the `ANDROID_SIGNING_KEY` Actions secret, plus `ALIAS`, `STORE_PASSWORD`, and `KEY_PASSWORD`. Keep a safe backup of the keystore and passwords; losing them prevents signing compatible updates.
3. Run **Actions → Build PIKO APK → Run workflow**. It builds a universal GMS APK and publishes it as the latest PIKO release. The app's APK button downloads the matching release asset.
4. Run **Actions → Deploy PIKO admin site → Run workflow**, or push an admin change. The panel will be at `https://ayushboii.github.io/PIKO/admin/`.
5. Create a fine-grained GitHub token limited to this repository with Contents read/write access. Open the admin page, enter the token, and publish news or contributors.

News is fetched when Piko opens. Announcement messages are checked by Android WorkManager about every six hours while online. Android notification permission must be allowed. Delivery is periodic, not instant Firebase push.
