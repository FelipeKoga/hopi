package dev.koga.hopi.analytics.internal

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class DispatchProjectionTest {
    private fun event(params: Map<*, *>, fields: String, name: String = "purchase", keys: List<String> = emptyList()): AnalyticsEvent =
        assertNotNull(DispatchProjection(keys, TestTimeSource()).event(name, params, fields, 7))

    private fun appEvent(params: Map<*, *>, keys: List<String> = emptyList(), clock: TestTimeSource = TestTimeSource()): AnalyticsEvent =
        assertNotNull(DispatchProjection(keys, clock).event("purchase", params, fields = null, timeMs = 7))

    @Test
    fun appKeysKeepTheirSpellingAndOrderWithoutInterpretingThemAsASelection() {
        val expected = linkedMapOf("Preço unitário" to 12.5, "sku,id" to "A", "数量" to 1L, "ok" to true, "none" to null)
        val params = SpyMap(expected)
        val event = appEvent(params)
        assertEquals(expected, event.params)
        assertEquals(expected.keys.toList(), event.params.keys.toList())
        assertEquals(expected.keys.toList(), params.valuesRead)
        assertFalse(event.partial)
    }

    @Test
    fun appCredentialsAreMaskedWithoutReadingEvenInsideCompoundKeys() {
        val secrets = listOf(
            "token", "user.api.key.value", "private.key", "X-Auth-Token", "Set-Cookie", "request[X.CSRF.Token]",
            "account[password]", " access token ", "meta.PartnerId", "meta[Client Ref]", "region.código.privado", "_",
        )
        val params = SpyMap(secrets.associateWith { "private" } + ("token_count" to "shown"))
        val event = appEvent(params, listOf("partner_id", "Client Ref", "código.privado", "_"))
        assertEquals(secrets.associateWith { AnalyticsLimits.REDACTED } + ("token_count" to "shown"), event.params)
        assertEquals(listOf("token_count"), params.valuesRead)
        assertFalse(event.partial)
    }

    @Test
    fun appOmissionsMarkTheEventPartialAndOtherValuesSurvive() {
        val longest = "a".repeat(64)
        val params = SpyMap(
            linkedMapOf(
                "" to 1, longest + "b" to 2, "items" to listOf(1), "child" to mapOf("a" to 1), "bad" to 1, longest to 3,
            ),
            failing = "bad",
        )
        val event = appEvent(params)
        assertEquals(mapOf<String, Any?>(longest to 3L), event.params)
        assertEquals(listOf("items", "child", "bad", longest), params.valuesRead)
        assertTrue(event.partial)
    }

    @Test
    fun appCallsStopAtTheFieldAndScanLimitsBeforeReadingAnotherEntry() {
        val full = (1..32).associate { "k$it" to it.toLong() }
        assertFalse(appEvent(full).partial)
        val over = SpyMap(full + ("extra" to 33L))
        val limited = appEvent(over)
        assertEquals(full, limited.params)
        assertEquals(32, over.steps)
        assertTrue(limited.partial)

        val nested = SpyMap((1..AnalyticsLimits.MAX_ENTRIES).associate { "k$it" to emptyList<Int>() } + ("extra" to 1))
        val scanned = appEvent(nested)
        assertEquals(AnalyticsLimits.MAX_ENTRIES, nested.steps)
        assertTrue(scanned.params.isEmpty())
        assertTrue(scanned.partial)
    }

    @Test
    fun appCallsStopBetweenEntriesWhenTheReadBudgetRunsOut() {
        val clock = TestTimeSource()
        val params = SpyMap(linkedMapOf("first" to "ok", "next" to "late")) { clock += 10.milliseconds }
        val event = appEvent(params, clock = clock)
        assertEquals(mapOf<String, Any?>("first" to "ok"), event.params)
        assertEquals(listOf("first"), params.valuesRead)
        assertTrue(event.partial)
    }

    @Test
    fun onlySelectedScalarsAreKept() {
        val params = mapOf(
            "text" to "EUR", "int" to 3, "short" to 4.toShort(), "byte" to 5.toByte(), "long" to 9L,
            "double" to 12.5, "float" to 0.1f, "bool" to true, "none" to null, "email" to "a@b.c",
        )
        val event = event(params, "text,int,short,byte,long,double,float,bool,none,absent")
        assertEquals("app", event.provider)
        assertEquals("purchase", event.name)
        assertEquals(7, event.timeMs)
        assertEquals(
            mapOf<String, Any?>(
                "text" to "EUR", "int" to 3L, "short" to 4L, "byte" to 5L, "long" to 9L,
                "double" to 12.5, "float" to 0.1, "bool" to true, "none" to null,
            ),
            event.params,
        )
        assertTrue(event.extras.isEmpty())
        assertFalse(event.partial)
    }

    @Test
    fun aFieldNotSelectedAndACredentialsValueAreNeverRead() {
        val params = SpyMap(mapOf("value" to 1, "email" to "a@b.c", "password" to "hunter2"))
        val event = event(params, "value,password,access_token")
        assertEquals(mapOf<String, Any?>("value" to 1L, "password" to "<redacted>"), event.params)
        assertEquals(listOf("value"), params.valuesRead)
        assertFalse(event.partial)
    }

    @Test
    fun withNoFieldsTheMapIsNotTouched() {
        val params = SpyMap(mapOf("value" to 1))
        val event = event(params, "")
        assertTrue(event.params.isEmpty())
        assertFalse(event.partial)
        assertEquals(0, params.walks)
    }

    @Test
    fun defaultCustomAndDottedCredentialsAreMasked() {
        val names = listOf(
            "X-Api-Key", "X-Auth-Token", "Set-Cookie", "metadata.X.Access.Token", "Cookie",
            "token", "Access-Token", "apiKey", "api_secret", "authorization", "partner_id",
            "user.password", "password.value", "api.key", "user.api.key", "a.PartnerId",
        )
        val event = event(names.associateWith { "secret" }, names.joinToString(","), keys = listOf("Partner-ID"))
        assertEquals(names.associateWith { AnalyticsLimits.REDACTED }, event.params)
        // The whole name counts, as in every other analytics event.
        assertEquals("shown", event(mapOf("token_count" to "shown"), "token_count").params["token_count"])
    }

    @Test
    fun aCredentialInAnyRunOfPartsIsMaskedAndNotRead() {
        val names = listOf(
            "user.api.key.value", "private.key.data", "private.key", "a.b.client.secret.c.d", "x.api..key.y", "auth.Api-Key.v1",
            "login.access.token.expires", "my.partner.id.value", "partnerId.raw", "session.id",
            "X-Api-Key", "X-Auth-Token", "Set-Cookie", "meta.X.Api.Key",
        )
        val params = SpyMap(names.associateWith { "secret" })
        val event = event(params, names.joinToString(","), keys = listOf("partner.id", "session_id", "", "-", "."))
        assertEquals(names.associateWith { AnalyticsLimits.REDACTED }, event.params)
        assertTrue(params.valuesRead.isEmpty())
    }

    @Test
    fun separatorOnlyCredentialsAreStillMaskedBeforeValuesAreRead() {
        val params = SpyMap(mapOf("_" to "secret", "_._" to "secret"))
        val event = event(params, "_,_._", keys = listOf("_", "_._"))
        assertEquals(mapOf("_" to AnalyticsLimits.REDACTED, "_._" to AnalyticsLimits.REDACTED), event.params)
        assertTrue(params.valuesRead.isEmpty())
    }

    @Test
    fun partsThatAreNotTogetherOrOnlyResembleACredentialAreShown() {
        val names = listOf("api.version.key", "key.api", "private.data.key", "tokens.count", "user.key", "a._.b")
        val event = event(names.associateWith { "shown" }, names.joinToString(","), keys = listOf("", "_", "."))
        assertEquals(names.associateWith { "shown" }, event.params)
    }

    @Test
    fun eachListIsAppliedAlsoWhenTheyAlternate() {
        val projection = DispatchProjection(emptyList(), TestTimeSource())
        val params = mapOf("value" to 1, "api.key.v" to "secret", "email" to "a@b.c")
        repeat(2) {
            assertEquals(mapOf<String, Any?>("value" to 1L), projection.event("n", params, "value", 7)?.params)
            assertEquals(mapOf<String, Any?>("api.key.v" to "<redacted>"), projection.event("n", params, "api.key.v", 7)?.params)
            assertNull(projection.event("n", params, "value,", 7))
        }
    }

    @Test
    fun fieldsKeepTheOrderTheyWereSelectedIn() {
        assertEquals(listOf("a", "b", "c"), event(linkedMapOf("c" to 3, "a" to 1, "b" to 2), "a,b,c").params.keys.toList())
    }

    @Test
    fun theWalkEndsOnceEveryFieldIsFound() {
        val params = SpyMap(linkedMapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4))
        assertFalse(event(params, "b,a").partial)
        assertEquals(2, params.steps)
    }

    @Test
    fun theWalkIsBoundedAndSaysWhenAFieldMayBeBeyondIt() {
        val limit = AnalyticsLimits.MAX_ENTRIES
        val full = SpyMap((1..limit).associate { "k$it" to it })
        val last = event(full, "k$limit,absent")
        assertEquals(mapOf<String, Any?>("k$limit" to limit.toLong()), last.params)
        assertFalse(last.partial)

        val over = SpyMap((1..limit + 1).associate { "k$it" to it })
        val beyond = event(over, "k1,k${limit + 1}")
        assertEquals(mapOf<String, Any?>("k1" to 1L), beyond.params)
        assertTrue(beyond.partial)
        assertEquals(limit, over.steps)
        assertEquals(listOf("k1"), over.valuesRead)
    }

    @Test
    fun keysThatAreNotStringsAreNotComparedOrAsked() {
        val hostile = object {
            // A map needs the hash to hold it; nothing else is allowed once it is in.
            override fun hashCode(): Int = 1
            override fun equals(other: Any?): Boolean = error("equals")
            override fun toString(): String = error("toString")
        }
        val event = event(linkedMapOf(hostile to "x", null to "y", 7 to "z", "value" to 1), "value")
        assertEquals(mapOf<String, Any?>("value" to 1L), event.params)
        assertFalse(event.partial)
    }

    @Test
    fun aWalkThatFailsKeepsWhatItFound() {
        val params = SpyMap(linkedMapOf("a" to 1, "b" to 2, "c" to 3), failingStep = 2)
        val event = event(params, "a,b,c")
        assertEquals(mapOf<String, Any?>("a" to 1L), event.params)
        assertTrue(event.partial)
    }

    @Test
    fun objectsAreLeftOutWithoutAskingThemAnything() {
        val hostile = object : CharSequence {
            override val length: Int get() = error("length")
            override fun get(index: Int): Char = error("get")
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = error("subSequence")
            override fun toString(): String = error("toString")
            override fun hashCode(): Int = error("hashCode")
            override fun equals(other: Any?): Boolean = error("equals")
        }
        val params = mapOf("object" to hostile, "map" to mapOf("a" to 1), "list" to listOf(1), "ok" to 1)
        val event = event(params, "object,map,list,ok")
        assertEquals(mapOf<String, Any?>("ok" to 1L), event.params)
        assertTrue(event.partial)
    }

    @Test
    fun aFailingReadLosesOnlyItself() {
        val params = SpyMap(mapOf("bad" to 1, "good" to 2), failing = "bad")
        val event = event(params, "bad,good")
        assertEquals(mapOf<String, Any?>("good" to 2L), event.params)
        assertTrue(event.partial)
    }

    @Test
    fun textIsCutPerStringAndPerEvent() {
        val long = "x".repeat(AnalyticsLimits.MAX_STRING_CHARS + 1)
        val one = event(mapOf("a" to long), "a", name = long)
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, one.name.length)
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, (one.params["a"] as String).length)
        assertTrue(one.partial)

        val names = (0 until 32).map { "k$it" }
        val all = event(names.associateWith { long }, names.joinToString(","))
        val chars = all.provider.length + all.name.length + all.params.entries.sumOf { it.key.length + (it.value as String).length }
        assertTrue(chars <= AnalyticsLimits.MAX_EVENT_CHARS, "$chars")
        assertTrue(all.approxBytes <= AnalyticsLimits.MAX_EVENT_CHARS * 2 + 1024, "${all.approxBytes}")
        assertTrue(all.partial)
    }

    @Test
    fun aSlowMapIsLeftOnceTheTimeIsSpent() {
        val clock = TestTimeSource()
        val params = SpyMap((0 until 5).associate { "k$it" to it }) { clock += 6.milliseconds }
        val event = assertNotNull(DispatchProjection(emptyList(), clock).event("slow", params, "k0,k1,k2,k3,k4", 7))
        assertEquals(mapOf<String, Any?>("k0" to 0L, "k1" to 1L), event.params)
        assertEquals(listOf("k0", "k1"), params.valuesRead)
        assertTrue(event.partial)
    }

    @Test
    fun aListThatIsNotExactSelectsNothingAndReadsNothing() {
        val tooMany = (0 until 33).joinToString(",") { "k$it" }
        val invalid = listOf(" ", "a, b", "a,", ",a", "a,,b", "1a", ".a", "-a", "é", "a b", "a\n", "a*", "a".repeat(65), tooMany, "a".repeat(5_000))
        for (fields in invalid) {
            val params = SpyMap(mapOf("a" to 1, "b" to 2))
            assertNull(DispatchProjection(emptyList()).event("n", params, fields, 7), "[$fields]")
            assertEquals(0, params.walks, "[$fields]")
        }
    }

    @Test
    fun aListAtItsLimitsIsAccepted() {
        val longest = (0 until 32).map { ("k$it" + "_.-".repeat(30)).take(64) }
        assertEquals(longest, dispatchFields(longest.joinToString(",")))
        assertEquals(listOf("_", "Z", "a9.b-c_d"), dispatchFields("_,Z,a9.b-c_d"))
        assertEquals(emptyList(), dispatchFields(""))
    }

    /** Records each step of a walk over the entries and each value read. Lookups fail: on some maps they are writes. */
    private class SpyMap(
        private val content: Map<String, Any?>,
        private val failing: String? = null,
        private val failingStep: Int? = null,
        private val onRead: () -> Unit = {},
    ) : Map<String, Any?> {
        var walks = 0
        var steps = 0
        val valuesRead = ArrayList<String>()

        override val entries: Set<Map.Entry<String, Any?>> = object : AbstractSet<Map.Entry<String, Any?>>() {
            override val size: Int get() = error("size")

            override fun iterator(): Iterator<Map.Entry<String, Any?>> {
                walks++
                val names = content.keys.iterator()
                return object : Iterator<Map.Entry<String, Any?>> {
                    override fun hasNext(): Boolean = names.hasNext()
                    override fun next(): Map.Entry<String, Any?> {
                        steps++
                        if (steps == failingStep) throw ConcurrentModificationException()
                        return SpyEntry(names.next())
                    }
                }
            }
        }

        private inner class SpyEntry(override val key: String) : Map.Entry<String, Any?> {
            override val value: Any?
                get() {
                    valuesRead += key
                    onRead()
                    if (key == failing) throw ClassCastException(key)
                    return content[key]
                }
        }

        override fun get(key: String): Any? = error("get")
        override fun containsKey(key: String): Boolean = error("containsKey")
        override val size: Int get() = error("size")
        override val keys: Set<String> get() = error("keys")
        override val values: Collection<Any?> get() = error("values")
        override fun isEmpty(): Boolean = error("isEmpty")
        override fun containsValue(value: Any?): Boolean = error("containsValue")
    }
}
