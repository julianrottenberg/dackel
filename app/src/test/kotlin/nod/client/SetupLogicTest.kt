package nod.client

import java.time.LocalDate
import java.util.Locale
import nod.client.logic.AppLogic
import nod.client.logic.AppSignIn
import nod.client.logic.MemoryLogic
import nod.client.logic.MoneyLogic
import nod.client.logic.OwnPage
import nod.client.logic.OwnPageLink
import nod.client.logic.OwnPages
import nod.client.logic.SignInReturn
import nod.client.logic.SignInStep
import nod.client.logic.UsageLogic
import nod.client.logic.VaultLogic
import nod.client.model.SetupParser
import nod.client.model.Usage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SetupLogicTest {
    private val server = "https://nod.example.ts.net"
    private val appId = "3b1c5c1e-1111-4111-8111-111111111111"
    private val code = "a".repeat(43)

    // Signing in to an app

    @Test
    fun aSignInGoesWhereItCanWork() {
        assertEquals(SignInStep.Form(appId), AppSignIn.stepOf("/apps?connect=$appId", server))
        assertEquals(SignInStep.Form(appId), AppSignIn.stepOf("$server/apps?connect=$appId", server))
        val service = "https://accounts.example.org/authorize?client_id=x&state=y"
        assertEquals(SignInStep.Browser(service), AppSignIn.stepOf(service, server))
        // The pages on the Nod server itself need a browser that reaches it.
        assertEquals(SignInStep.Computer("$server/api/apps/connect/$code"), AppSignIn.stepOf("/api/apps/connect/$code", server))
        assertEquals(
            SignInStep.Computer("http://127.0.0.1:4311/$code"),
            AppSignIn.stepOf("http://127.0.0.1:4311/$code", server),
        )
    }

    @Test
    fun aSignInWithoutEncryptionDoesNotOpenOnThePhone() {
        assertEquals(SignInStep.Unusable, AppSignIn.stepOf("http://accounts.example.org/authorize", server))
        assertEquals(
            SignInStep.Computer("http://192.168.1.5/login"),
            AppSignIn.stepOf("http://192.168.1.5/login", server),
        )
    }

    @Test
    fun anAddressThatHidesWhereItLeadsIsRefused() {
        for (bad in listOf("", "javascript:alert(1)", "https://accounts.example.org@evil.example/x", "intent://x#Intent;end", "https://")) {
            assertEquals(bad, SignInStep.Unusable, AppSignIn.stepOf(bad, if (bad.isEmpty()) "" else server))
        }
        assertNull(AppSignIn.formIn("/apps?connect=$appId&x=1"))
        assertNull(AppSignIn.formIn("/apps?connect=../x"))
    }

    @Test
    fun onlyTheReturnOfThisSignInIsHandedOver() {
        val back = "http://localhost:4310/api/apps/callback?code=4%2F0Ab&state=$code&scope=mail"
        assertEquals(SignInReturn.Found("code=4%2F0Ab&state=$code&scope=mail"), AppSignIn.returnOf("  $back\n", code))
        assertEquals(SignInReturn.Found("code=4%2F0Ab&state=$code&scope=mail"), AppSignIn.returnOf(back, null))
        assertEquals(SignInReturn.OtherSignIn, AppSignIn.returnOf(back, "b".repeat(43)))
        val wrong = listOf(
            "hello",
            "https://accounts.example.org/authorize?state=$code",
            "http://localhost:4310/api/apps/callback",
            "http://localhost:4310/api/apps/callback?code=x",
            "http://localhost:4310/api/apps/callback?state=$code&state=$code",
            "http://localhost:4310/api/apps/callback?state=short",
            "ftp://localhost/api/apps/callback?state=$code",
            "http://localhost:4310/api/apps/callback/../../state?state=$code",
            "http://localhost:4310/api/apps/callback?state=$code&x=" + "y".repeat(9_000),
        )
        for (text in wrong) assertEquals(text, SignInReturn.NotIt, AppSignIn.returnOf(text, code))
    }

    @Test
    fun nodsWordForTheOutcomeIsRead() {
        assertEquals("connected", AppSignIn.outcomeOf("/connected.html?connection=connected"))
        assertEquals("expired", AppSignIn.outcomeOf("/connected.html?a=1&connection=expired#top"))
        assertEquals("failed", AppSignIn.outcomeOf("/connected.html"))
        assertEquals("failed", AppSignIn.outcomeOf(""))
    }

    @Test
    fun aSignInIsKnownByItsHash() =
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AppSignIn.hash("abc"))

    @Test
    fun theTokenIsFoundInBotFathersAnswer() {
        val token = "1234567890:AAExample_example-example0123456789"
        assertEquals(token, AppLogic.botToken("Use this token to access the HTTP API:\n$token\nKeep your token secure"))
        assertEquals(token, AppLogic.botToken(" $token "))
        assertEquals("nonsense", AppLogic.botToken(" nonsense "))
    }

    @Test
    fun signsComeFromTheServerOnly() {
        assertEquals("/api/apps/logo/mail", AppLogic.picturePath("/api/apps/logo/mail?v=2"))
        for (bad in listOf("", "https://cdn.example.org/mail.png", "//cdn.example.org/x", "/api/apps/../state", "/api/state")) {
            assertNull(bad, AppLogic.picturePath(bad))
        }
    }

    // Vault

    @Test
    fun websitesAreReadAsTyped() {
        assertEquals("https://example.org", VaultLogic.website(" Example.org "))
        assertEquals("https://example.org", VaultLogic.website("https://example.org/login?next=1"))
        assertEquals("http://example.org:8080", VaultLogic.website("http://example.org:8080/x"))
        for (bad in listOf("", "example", "my bank", "ftp://example.org", "https://ada@example.org", "example.", "https://")) {
            assertNull(bad, VaultLogic.website(bad))
        }
    }

    @Test
    fun aTypoInACardNumberIsNoticed() {
        assertEquals("4242424242424242", VaultLogic.cardNumber("4242 4242-4242 4242"))
        assertEquals("378282246310005", VaultLogic.cardNumber("378282246310005"))
        for (bad in listOf("4242424242424241", "4242", "4242 4242 4242 424x", "")) assertNull(bad, VaultLogic.cardNumber(bad))
    }

    @Test
    fun expiryDatesAreReadInTheUsualForms() {
        assertEquals(3 to 2029, VaultLogic.expiry("03/29"))
        assertEquals(3 to 2029, VaultLogic.expiry(" 3 / 2029 "))
        for (bad in listOf("13/29", "0/29", "0329", "03/1999", "03/029", "")) assertNull(bad, VaultLogic.expiry(bad))
        assertEquals("04/31", VaultLogic.expiryText(4, 2031))
    }

    // Memory

    @Test
    fun everyWordHasToBeInANote() {
        assertTrue(MemoryLogic.matches("Takes the train on Fridays", "friday TRAIN"))
        assertFalse(MemoryLogic.matches("Takes the train on Fridays", "friday bus"))
        assertTrue(MemoryLogic.matches("Takes the train", "  "))
        assertEquals("Weekly report", MemoryLogic.skillTitle("weekly-report"))
    }

    // Money

    @Test
    fun amountsAreInDollarsInEveryLanguage() {
        assertEquals("$25", MoneyLogic.text(25.0, Locale.US))
        assertEquals("$1.50", MoneyLogic.text(1.5, Locale.US))
        assertEquals("$0", MoneyLogic.text(0.0, Locale.US))
        assertEquals("<$0.01", MoneyLogic.text(0.004, Locale.US))
        assertEquals("1,50\u00a0$", MoneyLogic.text(1.5, Locale.GERMANY))
    }

    @Test
    fun limitsAreReadWithPointOrComma() {
        assertEquals(25.0, MoneyLogic.limit(" $ 25 ")!!, 0.0)
        assertEquals(25.5, MoneyLogic.limit("25,50")!!, 0.0)
        for (bad in listOf("", "0", "0.50", "-5", "1.000,00", "many", "1e3")) assertNull(bad, MoneyLogic.limit(bad))
        assertEquals("25", MoneyLogic.typed(25.0))
        assertEquals("25.50", MoneyLogic.typed(25.5))
    }

    // Usage

    private fun usage(spent: Double, limit: Double?, elapsed: Double = 10.0, zone: String = "America/New_York"): Usage {
        val month = JSONObject().put("start", "2026-12-01T05:00:00.000Z").put("timeZone", zone).put("days", 31)
            .put("elapsedDays", elapsed).put("spentUsd", spent).put("forecastUsd", if (elapsed > 0) spent / elapsed * 31 else 0.0)
            .put("daily", JSONArray(List(31) { 1.0 }))
        val json = JSONObject().put("month", month)
        if (limit != null) json.put("limit", JSONObject().put("monthlyUsd", limit).put("reached", spent >= limit))
        return SetupParser.usage(json)
    }

    @Test
    fun theMonthIsTheOneOfTheServer() {
        val usage = usage(10.0, null, elapsed = 9.2)
        assertEquals(LocalDate.of(2026, 12, 1), UsageLogic.firstDay(usage))
        assertEquals(LocalDate.of(2027, 1, 1), UsageLogic.resets(usage))
        assertEquals("a Nod that does not name its zone", LocalDate.of(2026, 12, 1), UsageLogic.firstDay(usage(10.0, null, zone = "")))
        assertEquals(10, UsageLogic.daysSoFar(usage))
        assertEquals(1, UsageLogic.daysSoFar(usage(0.0, null, elapsed = 0.0)))
    }

    @Test
    fun theDayTheLimitIsReachedFollowsFromThePace() {
        assertEquals(LocalDate.of(2026, 12, 21), UsageLogic.crossing(usage(10.0, 20.0)))
        assertNull("it lasts", UsageLogic.crossing(usage(10.0, 31.0)))
        assertNull("no limit", UsageLogic.crossing(usage(10.0, null)))
        assertNull("it is reached already", UsageLogic.crossing(usage(20.0, 20.0)))
        assertNull("nothing spent", UsageLogic.crossing(usage(0.0, 20.0)))
    }

    @Test
    fun theChartEndsAtARoundNumber() {
        assertEquals(1.0, UsageLogic.topLine(0.0), 0.0)
        assertEquals(3.0, UsageLogic.topLine(2.35), 1e-9)
        assertEquals(0.4, UsageLogic.topLine(0.31), 1e-9)
        assertEquals(10.0, UsageLogic.topLine(9.0), 1e-9)
        assertEquals(20.0, UsageLogic.topLine(20.0), 1e-9)
    }

    // Links to Nod's own pages

    @Test
    fun linksToNodsPagesOpenInTheApp() {
        assertEquals(OwnPageLink(OwnPage.MEMORY), OwnPages.of("/memory", server))
        assertEquals(OwnPageLink(OwnPage.MEMORY), OwnPages.of("/settings/memory", server))
        assertEquals(OwnPageLink(OwnPage.USAGE), OwnPages.of("$server/usage", server))
        assertEquals(OwnPageLink(OwnPage.USAGE), OwnPages.of("/trust", server))
        assertEquals(OwnPageLink(OwnPage.VAULT), OwnPages.of("https://NOD.example.ts.net:443/vault", server))
        assertEquals(OwnPageLink(OwnPage.VAULT, addCard = true), OwnPages.of("/vault?add=card", server))
        assertEquals(OwnPageLink(OwnPage.APPS, appId), OwnPages.of("$server/apps?connect=$appId", server))
        assertEquals(OwnPageLink(OwnPage.SETTINGS), OwnPages.of("$server/settings", server))
        assertEquals(OwnPageLink(OwnPage.NOD_SETTINGS), OwnPages.of("/settings/notifications", server))
        assertEquals(OwnPageLink(OwnPage.NOD_SETTINGS), OwnPages.of("/settings/voice", server))
        assertEquals(OwnPageLink(OwnPage.MODELS), OwnPages.of("/settings/models", server))
    }

    @Test
    fun noOtherPagePassesForNods() {
        val others = listOf(
            "https://example.org/memory",
            "http://nod.example.ts.net/memory",
            "https://nod.example.ts.net:8443/memory",
            "https://nod.example.ts.net@example.org/memory",
            "https://ada@nod.example.ts.net/memory",
            "$server/memory#x",
            "$server/memory/x",
            "$server/apps?connect=x",
            "/memory?x=1",
            "//example.org/memory",
            "memory",
        )
        for (url in others) assertNull(url, OwnPages.of(url, server))
        assertNull("no server yet", OwnPages.of("https://example.org/memory", ""))
    }
}
