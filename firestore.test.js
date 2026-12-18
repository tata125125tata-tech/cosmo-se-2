const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const REGULAR_UID = "regular_user_123";
const ADMIN_UID = "admin_user_999";
const ADMIN_EMAIL = "tata125125tata@gmail.com";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("app_config/android allows single-document get for store clients and denies collection list", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("app_config").doc("android").set({
      version_control: true,
      blocked_versions: ["1.0"],
      latest_version: "1.0.1",
      download_url: "https://example.com/cosmo.apk",
      display_mode: "fullscreen",
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertSucceeds(unauthDb.collection("app_config").doc("android").get());
  await assertFails(unauthDb.collection("app_config").doc("ios").get());
  await assertFails(unauthDb.collection("app_config").get());
});

test("non-admin and unauthenticated users cannot write app_config/android or admins", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const regularDb = testEnv.authenticatedContext(REGULAR_UID, {
    email: "someone@example.com",
    email_verified: true,
  }).firestore();
  const unverifiedAdminDb = testEnv.authenticatedContext("spoof_uid", {
    email: ADMIN_EMAIL,
    email_verified: false,
  }).firestore();

  const validPayload = {
    version_control: true,
    blocked_versions: ["1.0"],
    latest_version: "1.0.1",
    download_url: "https://example.com/cosmo.apk",
    display_mode: "dialog",
  };

  await assertFails(unauthDb.collection("app_config").doc("android").set(validPayload));
  await assertFails(regularDb.collection("app_config").doc("android").set(validPayload));
  await assertFails(unverifiedAdminDb.collection("app_config").doc("android").set(validPayload));
  await assertFails(regularDb.collection("admins").doc(REGULAR_UID).set({ role: "admin" }));
});

test("verified admin can create and update app_config/android with valid schema and rejects invalid payloads", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, {
    email: ADMIN_EMAIL,
    email_verified: true,
  }).firestore();

  await assertSucceeds(
    adminDb.collection("app_config").doc("android").set({
      version_control: true,
      blocked_versions: ["1.0"],
      latest_version: "1.0.1",
      download_url: "https://example.com/cosmo.apk",
      display_mode: "fullscreen",
      updated_at: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(
    adminDb.collection("app_config").doc("android").update({
      display_mode: "dialog",
      version_control: false,
      updated_at: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field
  await assertFails(
    adminDb.collection("app_config").doc("android").set({
      version_control: true,
      blocked_versions: ["1.0"],
      latest_version: "1.0.1",
      download_url: "https://example.com/cosmo.apk",
      display_mode: "fullscreen",
      ghost_field: true,
    })
  );

  // Reject invalid display_mode
  await assertFails(
    adminDb.collection("app_config").doc("android").update({
      display_mode: "popup_invalid",
    })
  );

  // Reject delete
  await assertFails(adminDb.collection("app_config").doc("android").delete());
});
