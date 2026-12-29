import { onCall, HttpsError } from "firebase-functions/v2/https";
import { onSchedule } from "firebase-functions/v2/scheduler";
import { initializeApp } from "firebase-admin/app";
import { getFirestore, FieldValue, Timestamp } from "firebase-admin/firestore";
import { getAuth } from "firebase-admin/auth";

initializeApp();
const db = getFirestore();

export const createCallSession = onCall({ region: "asia-south1" }, async (request) => {
  if (!request.auth) throw new HttpsError("unauthenticated", "Login required");
  const staffId = String(request.data?.staffId ?? "");
  if (!staffId) throw new HttpsError("invalid-argument", "staffId required");

  return await db.runTransaction(async (tx) => {
    const staffRef = db.collection("staff").doc(staffId);
    const staffSnap = await tx.get(staffRef);
    if (!staffSnap.exists || staffSnap.data()?.status !== "ONLINE") {
      throw new HttpsError("failed-precondition", "This Thozhi is not available");
    }
    const userRef = db.collection("users").doc(request.auth!.uid);
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) throw new HttpsError("failed-precondition", "User profile missing");

    // Lock staff atomically. RTC token must be minted by a configured voice-provider
    // token service after this reservation is created.
    tx.update(staffRef, { status: "BUSY", activeCallUserId: request.auth!.uid });
    const callRef = db.collection("calls").doc();
    tx.create(callRef, {
      userId: request.auth!.uid, staffId, status: "RINGING",
      createdAt: FieldValue.serverTimestamp(), rateCoinsPerSecond: 3,
      billedSeconds: 0, settledCoins: 0
    });
    return { callId: callRef.id, status: "RINGING" };
  });
});

export const settleCompletedCall = onCall({ region: "asia-south1" }, async (request) => {
  if (!request.auth || request.auth.token.role !== "admin") {
    throw new HttpsError("permission-denied", "Admin only");
  }
  const callId = String(request.data?.callId ?? "");
  const billedSeconds = Number(request.data?.billedSeconds);
  if (!callId || !Number.isInteger(billedSeconds) || billedSeconds < 0) {
    throw new HttpsError("invalid-argument", "Invalid settlement input");
  }
  await db.runTransaction(async (tx) => {
    const callRef = db.collection("calls").doc(callId);
    const callSnap = await tx.get(callRef);
    if (!callSnap.exists || callSnap.data()?.status === "SETTLED") {
      throw new HttpsError("failed-precondition", "Call missing or already settled");
    }
    const c = callSnap.data()!;
    const coins = billedSeconds * 3;
    const staffCoins = Math.floor(coins * 0.30);
    const companyCoins = coins - staffCoins;
    const walletRef = db.collection("wallets").doc(c.userId);
    const walletSnap = await tx.get(walletRef);
    const balance = Number(walletSnap.data()?.balanceCoins ?? 0);
    if (balance < coins) throw new HttpsError("failed-precondition", "Insufficient wallet balance");

    tx.update(walletRef, { balanceCoins: balance - coins, updatedAt: FieldValue.serverTimestamp() });
    tx.update(callRef, { status: "SETTLED", billedSeconds, settledCoins: coins,
      staffCommissionCoins: staffCoins, companyCoins, settledAt: FieldValue.serverTimestamp() });
    tx.set(db.collection("staffEarnings").doc(c.staffId), {
      eligibleCoins: FieldValue.increment(staffCoins),
      lifetimeCompletedMinutes: FieldValue.increment(Math.floor(billedSeconds / 60)),
      updatedAt: FieldValue.serverTimestamp()
    }, { merge: true });
    tx.set(db.collection("walletLedger").doc(), {
      userId: c.userId, callId, type: "CALL_DEBIT", coins,
      createdAt: FieldValue.serverTimestamp()
    });
  });
  return { ok: true };
});

// Every Wednesday 20:00 Asia/Kolkata: reset only current-week counters.
// Historical calls, ledgers, staff lifetime minutes and payout history are retained.
export const weeklyReset = onSchedule({
  schedule: "0 20 * * 3",
  timeZone: "Asia/Kolkata",
  region: "asia-south1"
}, async () => {
  const now = Timestamp.now();
  const batch = db.batch();
  const weekly = await db.collection("staff").get();
  weekly.docs.forEach(doc => batch.update(doc.ref, {
    weeklyCallCount: 0, weeklyCallMinutes: 0, weeklyEligibleCoins: 0,
    weeklyResetAt: now
  }));
  const event = db.collection("weeklyResetHistory").doc();
  batch.set(event, { eventId: event.id, resetAt: now, status: "COMPLETED",
    staffCount: weekly.size, timezone: "Asia/Kolkata" });
  await batch.commit();
});
