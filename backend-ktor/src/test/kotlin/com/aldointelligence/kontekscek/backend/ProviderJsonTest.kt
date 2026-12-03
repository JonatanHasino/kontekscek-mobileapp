package com.aldointelligence.kontekscek.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProviderJsonTest {

    @Test
    fun `extract JSON dari markdown fence`() {
        val raw = "```json\n{\"schemaVersion\":1,\"issues\":[]}\n```"
        assertEquals("""{"schemaVersion":1,"issues":[]}""", ProviderJson.extractObject(raw))
    }

    @Test
    fun `extract JSON dari teks pembuka dan penutup`() {
        val raw = "Berikut hasilnya:\n{\"schemaVersion\":1,\"issues\":[{\"title\":\"{bukan objek}\"}]}\nSemoga membantu."
        assertEquals(
            """{"schemaVersion":1,"issues":[{"title":"{bukan objek}"}]}""",
            ProviderJson.extractObject(raw),
        )
    }

    @Test
    fun `extract JSON dengan kurung kurawal di dalam string`() {
        val raw = """{"rewrittenPrompt":"Gunakan format {poin} dan jangan {mengarang}"}"""
        assertEquals(raw, ProviderJson.extractObject(raw))
    }

    @Test
    fun `bukan JSON mengembalikan null`() {
        assertNull(ProviderJson.extractObject("Model sedang sibuk, coba lagi."))
        assertNull(ProviderJson.extractObject(""))
    }
}
