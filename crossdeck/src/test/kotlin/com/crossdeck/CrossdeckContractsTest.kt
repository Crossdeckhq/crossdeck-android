package com.crossdeck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `CrossdeckContracts` is showcased in the README, so it must load the
 * contracts.json actually bundled in the AAR — and a registry newer
 * than this SDK must never make it throw.
 */
class CrossdeckContractsTest {

    @Test
    fun `loads the real bundled contracts resource`() {
        val all = CrossdeckContracts.all()
        assertTrue("bundled registry must not be empty", all.isNotEmpty())
        assertEquals(Sdk.VERSION, CrossdeckContracts.sdkVersion)
        assertEquals("com.cross-deck:crossdeck:${Sdk.VERSION}", CrossdeckContracts.bundledIn)
        for (c in CrossdeckContracts.allIncludingHistorical()) {
            assertTrue("${c.id} must apply to android", ContractAppliesTo.ANDROID in c.appliesTo)
            assertTrue("${c.id} has a known pillar", c.pillar != ContractPillar.UNKNOWN)
            assertTrue("${c.id} has a known status", c.status != ContractStatus.UNKNOWN)
        }
    }

    @Test
    fun `README example works against the bundled resource`() {
        val isolation = CrossdeckContracts.byId("per-user-cache-isolation")
        assertNotNull(isolation)
        assertEquals(ContractStatus.ENFORCED, isolation!!.status)
        assertEquals(ContractPillar.ENTITLEMENTS, isolation.pillar)
        assertTrue(CrossdeckContracts.byPillar(ContractPillar.ENTITLEMENTS).isNotEmpty())
    }

    @Test
    fun `diagnostics pillar is recognised`() {
        assertEquals(ContractPillar.DIAGNOSTICS, ContractPillar.fromWire("diagnostics"))
        val lock = CrossdeckContracts.byId("contract-failed-payload-schema-lock")
        assertNotNull(lock)
        assertEquals(ContractPillar.DIAGNOSTICS, lock!!.pillar)
    }

    @Test
    fun `unknown pillar status and appliesTo values map to UNKNOWN instead of throwing`() {
        assertEquals(ContractPillar.UNKNOWN, ContractPillar.fromWire("quantum"))
        assertEquals(ContractStatus.UNKNOWN, ContractStatus.fromWire("beta"))
        assertEquals(ContractAppliesTo.UNKNOWN, ContractAppliesTo.fromWire("fridge"))
        // The literal "unknown" is not a real wire value either.
        assertEquals(ContractPillar.UNKNOWN, ContractPillar.fromWire("unknown"))
    }

    @Test
    fun `a future registry with new vocabulary and a malformed entry parses without throwing`() {
        val json = """
            {
              "sdkVersion": "9.9.9",
              "bundledIn": "com.cross-deck:crossdeck:9.9.9",
              "contracts": [
                {
                  "id": "future-contract",
                  "pillar": "quantum",
                  "status": "beta",
                  "claim": "c",
                  "appliesTo": ["android", "fridge"],
                  "codeRef": [],
                  "testRef": [],
                  "registeredAt": "2027-01-01",
                  "firstRegisteredIn": "x",
                  "bundledIn": "com.cross-deck:crossdeck:9.9.9"
                },
                { "id": "broken-entry" },
                {
                  "id": "known-contract",
                  "pillar": "revenue",
                  "status": "enforced",
                  "claim": "c",
                  "appliesTo": ["android"],
                  "codeRef": ["a.kt"],
                  "testRef": [{ "file": "f", "name": "n" }],
                  "registeredAt": "2026-01-01",
                  "firstRegisteredIn": "x",
                  "bundledIn": "com.cross-deck:crossdeck:9.9.9"
                }
              ]
            }
        """.trimIndent()

        val bundle = CrossdeckContracts.parseBundle(json)

        assertEquals(listOf("future-contract", "known-contract"), bundle.contracts.map { it.id })
        val future = bundle.contracts[0]
        assertEquals(ContractPillar.UNKNOWN, future.pillar)
        assertEquals(ContractStatus.UNKNOWN, future.status)
        assertEquals(listOf(ContractAppliesTo.ANDROID, ContractAppliesTo.UNKNOWN), future.appliesTo)
        assertEquals(ContractPillar.REVENUE, bundle.contracts[1].pillar)
    }
}
