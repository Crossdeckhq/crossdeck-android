package com.crossdeck

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * Google Play purchase path, asserted on the wire:
 *   - syncPurchases sends productId (one-time products need it);
 *   - handleBillingResult syncs every purchase with a token, whatever
 *     its signature;
 *   - the same purchase always produces the same body AND the same
 *     Idempotency-Key, so a retry or a second delivery replays instead
 *     of hitting idempotency_key_in_use.
 */
class PurchaseSyncTest {

    private lateinit var server: FakeBackend
    private lateinit var cd: Crossdeck

    @Before
    fun setUp() {
        AutoTracker.shared.resetForTesting()
        ErrorCapture.shared.resetForTesting()
        server = FakeBackend()
        cd = Crossdeck.start(TestApplication(newTempDir()), testOptions(server))
    }

    @After
    fun tearDown() {
        runCatching { cd.stop() }
        server.close()
        AutoTracker.shared.resetForTesting()
        ErrorCapture.shared.resetForTesting()
    }

    private fun purchase(
        token: String = "play-token-abc",
        productId: String = "coins_100",
        signature: String? = "sig",
        isAcknowledged: Boolean = true,
    ) = BillingPurchase(
        productId = productId,
        orderId = "GPA.1234",
        purchaseToken = token,
        purchaseTimeMillis = 1_700_000_000_000L,
        signature = signature,
        isAcknowledged = isAcknowledged,
    )

    private fun syncRequests() = server.requests("/purchases/sync")

    private fun awaitSyncs(count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (syncRequests().size < count && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(count, syncRequests().size)
    }

    // ---- 11. productId -------------------------------------------------

    @Test
    fun `syncPurchases sends productId for the google rail`() {
        runBlocking {
            cd.syncPurchases(AuditRail.GOOGLE, purchaseToken = "play-token-abc", productId = "coins_100")
        }
        val body = syncRequests().single().json()
        assertEquals("google", body.getString("rail"))
        assertEquals("play-token-abc", body.getString("purchaseToken"))
        assertEquals("coins_100", body.getString("productId"))
    }

    @Test
    fun `syncPurchases without productId stays source compatible and omits it`() {
        runBlocking { cd.syncPurchases(AuditRail.GOOGLE, purchaseToken = "play-token-abc") }
        assertFalse(syncRequests().single().json().has("productId"))
    }

    @Test
    fun `productId is not sent on the apple rail`() {
        runBlocking {
            cd.syncPurchases(AuditRail.APPLE, signedTransactionInfo = "eyJ.jws.sig", productId = "coins_100")
        }
        val req = syncRequests().single()
        assertFalse(req.json().has("productId"))
        assertEquals("a66b1640-efaf-bb4d-1261-6650033bf111", req.header("Idempotency-Key"))
    }

    @Test
    fun `handleBillingResult forwards the purchase productId`() {
        cd.handleBillingResult(0, listOf(purchase()))
        awaitSyncs(1)
        val body = syncRequests().single().json()
        assertEquals("coins_100", body.getString("productId"))
        assertEquals("play-token-abc", body.getString("purchaseToken"))
    }

    // ---- 12. sync without a signature ---------------------------------

    @Test
    fun `handleBillingResult syncs a purchase whose signature is null`() {
        cd.handleBillingResult(0, listOf(purchase(signature = null)))
        awaitSyncs(1)
    }

    @Test
    fun `handleBillingResult syncs a purchase whose signature is empty`() {
        val result = AtomicReference<Result<Unit>?>(null)
        cd.handleBillingResult(0, listOf(purchase(signature = ""))) { _, r -> result.set(r) }
        awaitSyncs(1)
        val deadline = System.currentTimeMillis() + 2_000
        while (result.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(result.get()!!.isSuccess)
    }

    @Test
    fun `handleBillingResult skips a purchase without a token`() {
        cd.handleBillingResult(0, listOf(purchase(token = "")))
        Thread.sleep(300)
        assertTrue(syncRequests().isEmpty())
    }

    // ---- 13. idempotency ----------------------------------------------

    @Test
    fun `auto and manual sync of one purchase send identical bodies and keys`() {
        cd.handleBillingResult(0, listOf(purchase(signature = null)))
        awaitSyncs(1)
        runBlocking {
            cd.syncPurchases(AuditRail.GOOGLE, purchaseToken = "play-token-abc", productId = "coins_100")
        }
        val (auto, manual) = syncRequests()
        assertEquals(auto.body, manual.body)
        assertEquals(auto.header("Idempotency-Key"), manual.header("Idempotency-Key"))
        assertEquals("3db52946-0c04-1822-03d4-65180048890f", auto.header("Idempotency-Key"))
    }

    @Test
    fun `redelivery after acknowledgement sends the same body under the same key`() {
        cd.handleBillingResult(0, listOf(purchase(isAcknowledged = false, signature = "sig-1")))
        awaitSyncs(1)
        cd.handleBillingResult(0, listOf(purchase(isAcknowledged = true, signature = "sig-2")))
        awaitSyncs(2)
        val (first, second) = syncRequests()
        assertEquals(first.body, second.body)
        assertEquals(first.header("Idempotency-Key"), second.header("Idempotency-Key"))
        // Client-side metadata the backend ignores is no longer on the wire.
        val body = first.json()
        for (field in listOf("purchaseTimeMillis", "orderId", "signature", "isAcknowledged")) {
            assertFalse(field, body.has(field))
        }
    }

    @Test
    fun `different bodies never share a key`() {
        runBlocking {
            cd.syncPurchases(AuditRail.GOOGLE, purchaseToken = "play-token-abc")
            cd.syncPurchases(AuditRail.GOOGLE, purchaseToken = "play-token-abc", productId = "coins_100")
            cd.syncPurchases(
                AuditRail.GOOGLE,
                purchaseToken = "play-token-abc",
                productId = "coins_100",
                appAccountToken = "acct-1",
            )
        }
        val reqs = syncRequests()
        assertEquals(3, reqs.map { it.body }.toSet().size)
        assertEquals(3, reqs.map { it.header("Idempotency-Key") }.toSet().size)
        // Token-only keeps the original cross-SDK key (React Native, Android 2.0.1).
        assertEquals("b32bc001-9412-65dc-5474-226a90826eb2", reqs[0].header("Idempotency-Key"))
        assertEquals("b92bccc6-eb93-48a3-6281-ab40a4e2ed04", reqs[2].header("Idempotency-Key"))
    }

    @Test
    fun `key derivation pins the canonical google strings`() {
        assertEquals(
            "b32bc001-9412-65dc-5474-226a90826eb2",
            IdempotencyKey.deriveForPurchase(rail = "google", purchaseToken = "play-token-abc"),
        )
        assertEquals(
            "3db52946-0c04-1822-03d4-65180048890f",
            IdempotencyKey.deriveForPurchase(rail = "google", purchaseToken = "play-token-abc", productId = "coins_100"),
        )
        // Empty optional fields are treated as absent, like the body encoder does.
        assertEquals(
            IdempotencyKey.deriveForPurchase(rail = "google", purchaseToken = "play-token-abc"),
            IdempotencyKey.deriveForPurchase(
                rail = "google",
                purchaseToken = "play-token-abc",
                productId = "",
                appAccountToken = "",
            ),
        )
        assertNotEquals(
            IdempotencyKey.deriveForPurchase(rail = "google", purchaseToken = "t", productId = "a"),
            IdempotencyKey.deriveForPurchase(rail = "google", purchaseToken = "t", productId = "b"),
        )
        // Apple ignores the google-only fields: the pinned oracle holds.
        assertEquals(
            "a66b1640-efaf-bb4d-1261-6650033bf111",
            IdempotencyKey.deriveForPurchase(
                rail = "apple",
                signedTransactionInfo = "eyJ.jws.sig",
                productId = "x",
                appAccountToken = "y",
            ),
        )
    }
}
