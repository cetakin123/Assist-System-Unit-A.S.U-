import { readFileSync } from "node:fs";
import { describe, it, before, after, beforeEach } from "node:test";
import assert from "node:assert";
import {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds
} from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc, updateDoc, deleteDoc, collection, getDocs, serverTimestamp } from "firebase/firestore";

const PROJECT_ID = "gen-lang-client-0791154132";
let testEnv;

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules: readFileSync("firestore.rules", "utf8"),
      host: "127.0.0.1",
      port: 8085
    }
  });
});

after(async () => {
  await testEnv?.cleanup();
});

beforeEach(async () => {
  await testEnv?.clearFirestore();
});

function sampleMemory(uid) {
  return {
    uid,
    title: "Preferensi Musik",
    content: "Suka musik akustik santai di pagi hari",
    category: "Preferensi",
    pinned: true,
    usageCount: 2,
    updatedAtMs: Date.now(),
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  };
}

describe("A.S.U Firestore Security Rules", () => {
  it("denies unauthenticated access to user memories", async () => {
    const anonDb = testEnv.unauthenticatedContext().firestore();
    await assertFails(getDocs(collection(anonDb, "users/alice/memories")));
    await assertFails(setDoc(doc(anonDb, "users/alice/memories/m1"), sampleMemory("alice")));
  });

  it("allows owner CRUD on memories and blocks cross-user reads/writes", async () => {
    const aliceDb = testEnv.authenticatedContext("alice", { email: "alice@example.com" }).firestore();
    const bobDb = testEnv.authenticatedContext("bob", { email: "bob@example.com" }).firestore();

    await assertSucceeds(setDoc(doc(aliceDb, "users/alice/memories/m1"), sampleMemory("alice")));
    await assertSucceeds(getDoc(doc(aliceDb, "users/alice/memories/m1")));
    await assertFails(getDoc(doc(bobDb, "users/alice/memories/m1")));
    await assertFails(setDoc(doc(bobDb, "users/alice/memories/m2"), sampleMemory("bob")));
    await assertFails(deleteDoc(doc(bobDb, "users/alice/memories/m1")));
    await assertSucceeds(deleteDoc(doc(aliceDb, "users/alice/memories/m1")));
  });

  it("enforces field validation and immutable createdAt on update", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore();
    const ref = doc(aliceDb, "users/alice/memories/m1");
    await assertSucceeds(setDoc(ref, sampleMemory("alice")));
    await assertFails(updateDoc(ref, { createdAt: serverTimestamp(), updatedAt: serverTimestamp(), title: "Tampered" }));
    await assertFails(setDoc(doc(aliceDb, "users/alice/memories/m_bad"), {
      uid: "alice",
      title: "",
      content: "empty title should fail",
      category: "Preferensi",
      pinned: false,
      usageCount: 1,
      updatedAtMs: Date.now(),
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp()
    }));
  });
});
