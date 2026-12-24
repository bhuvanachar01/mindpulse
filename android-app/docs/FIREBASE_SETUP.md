# Firebase cloud upload: setup

Each time a recording is saved (**Stop and save**), the app:
1. writes the checked export (`.aimh-ecg.json` + `.sha256`) as before;
2. writes CSV copies to the phone's **Download/Mindpulse** folder (`rec-…_ecg.csv`, and `rec-…_gsr.csv` when GSR samples exist);
3. uploads the recording to **Cloud Firestore**, if the app was built with a Firebase project.

Cloud Firestore works on Firebase's free **Spark** plan (1 GiB stored, 20,000 writes a day). A 10-minute recording is about 15 documents and 2–3 MB, so 50 recordings fit easily.

## One-time setup (about 15 minutes; you need a Google account)

1. Go to <https://console.firebase.google.com> → **Add project** (Google Analytics is not needed).
2. **Build → Firestore Database → Create database.** Choose a location near you (for example `asia-south1`, Mumbai) and start in **production mode**.
3. **Firestore → Rules:** replace the rules with the contents of `firebase/firestore.rules` and click **Publish**. Phones can then write but never read.
4. **Build → Authentication → Get started → Sign-in method → Anonymous → Enable.**
5. **Project settings → Your apps → Add app → Android.** Package name: `com.mindful.app`. Download **google-services.json**.
6. Put the file at `android-app/app/google-services.json` and rebuild (`gradlew assembleDebug`). The build turns the upload on only when this file is there.

## What is stored

- `recordings/{recordingId}`: participant code, export checksum, sample counts, integrity counters, ECG and GSR conversion values, phases, upload time.
- `recordings/{recordingId}/chunks/{id}`: raw samples, up to 10,000 per document: `signal` (`ecg` or `gsr`), `device_time_us`, `counts`.

ECG mV = counts × `ecg_vref_mv` / `ecg_full_scale_counts` / `ecg_gain`. GSR mV = counts × `gsr_full_scale_mv` / 32768 (voltage at the ADC input, not skin conductance).

## Before uploading real participants

Uploading moves personal physiological data off the phone. Your ethics approval and consent form must say the data is stored in Google Firebase, where, and for how long. Use participant codes only, never names.

## If an upload fails

Without internet, the message says **Queued** (Firestore sends it later) or **Not uploaded**. Tap **Upload to cloud** under the recording to try again. Uploading the same recording again overwrites the same documents; it does not duplicate them.
