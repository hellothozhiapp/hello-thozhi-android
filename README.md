# HELLO THOZHI — Android production starter

Native Android app starter using Kotlin + Jetpack Compose + Firebase.

## Included
- Firebase Phone Authentication (real SMS OTP after Firebase project setup)
- Firestore-backed staff directory
- Online staff shown first with Call action; Busy staff shown below; Offline staff hidden
- Staff profile view and lifetime completed call minutes
- Wallet balance display and recharge entry point
- Security-first Firestore rules
- Cloud Functions starter for server-side call settlement and weekly reset

## Important
This is a production-oriented source foundation, **not a published or fully connected production service yet**.
Before real users/payments/calls:
1. Firebase project `hello-thozhi-c88ac` and Android app package `com.hellothozhi.app` have been registered.
2. The matching `google-services.json` is included at `app/google-services.json`.
3. Configure Firebase Phone Auth, add SHA-1/SHA-256 fingerprints, review billing/quota and authorized regions.
4. Enable and configure Cloud Firestore, then deploy `firestore.rules` and Cloud Functions.
5. Implement and configure a payment gateway server integration (Razorpay/other; never put secret keys in the app).
6. Configure a voice provider (Agora or WebRTC SFU) and issue short-lived RTC tokens from a trusted backend.
7. Complete privacy policy, terms, grievance, safety, tax and app-store compliance reviews.

No demo OTP or hard-coded admin credentials are included. Admin/staff roles must be assigned by trusted server/admin tooling, never by the client.


## Phone OTP login added
The Android UI now starts with Firebase Phone Authentication: enter an E.164 number (India example: +91XXXXXXXXXX), request SMS OTP, then verify it. A signed-in Firebase user sees the staff directory; Sign out returns to login.

Before testing on a real device:
1. In Firebase Console > Authentication > Sign-in method, confirm Phone is enabled.
2. In Project settings > Your apps > Android app, add SHA-1 and SHA-256 fingerprints for the signing certificate used by the build. Phone Auth needs SHA-1 for Android app verification; add both fingerprints where available.
3. Confirm SMS region policy allows India (+91).
4. Test with Firebase fictional phone numbers first if configured; otherwise use a real number and observe Firebase SMS quotas/billing.
5. Install/build on a physical Android device. This environment did not have Gradle/Android SDK installed, so an APK has not been built or runtime-tested here.

Security note: the downloaded google-services.json is included for this Firebase Android app. It contains app/project identifiers and a client API key; restrict that key in Google Cloud where appropriate. Never put service-account keys or payment secrets in the Android app.
