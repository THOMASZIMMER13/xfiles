package io.github.thomaszimmer13.xfiles.data.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Recherche dans le texte : accents, extrait lisible, formats, fichiers illisibles. */
class TextSearchTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, text: String) = File(tmp.root, name).apply { writeText(text) }

    @Test fun findsWithoutAccentsAndShowsWholeWords() {
        val before = "mot ".repeat(50)
        val text = before + "La Médiathèque  est\nfermée le lundi " + "suite ".repeat(50)
        val excerpt = TextSearch("mediatheque EST fermee").find(file("a.txt", text))!!
        assertTrue(excerpt, "La Médiathèque est fermée le lundi" in excerpt)
        assertTrue(excerpt.startsWith("…mot") && excerpt.endsWith("suite…"))
        assertTrue(excerpt.length < 140)
    }

    @Test fun allWordsMustBeThere() {
        val f = file("a.txt", "facture du garage, montant à payer")
        assertNotNull(TextSearch("montant garage").find(f))
        assertNull(TextSearch("montant piscine").find(f))
        assertFalse("deux lettres trouveraient tout", TextSearch("du").isUseful)
        assertNull(TextSearch("du").find(f))
    }

    @Test fun edges() {
        assertEquals("abc", TextSearch("abc").snippet("abc"))
        assertEquals("fin abc", TextSearch("abc").snippet("fin abc"))
        // Accents décomposés (fichiers venus d'un Mac), majuscules accentuées, espaces insécables.
        assertNotNull(TextSearch("été 2024").snippet("L'E\u0301TE\u0301\u00A02024"))
        assertNull(TextSearch("abc").snippet(""))
        val long = "x".repeat(5000) + "abc" + "y".repeat(5000)
        assertTrue("un mot sans fin ne donne pas un extrait sans fin", TextSearch("abc").snippet(long)!!.length < 20)
    }

    @Test fun readsWordAndHtmlTextOnly() {
        val html = file("page.html", "<html><body class=\"menu\"><p>Bonjour <b>tout</b> le monde</p></body></html>")
        assertNotNull(TextSearch("bonjour tout le monde").find(html))
        assertNull("les balises ne sont pas du texte", TextSearch("body class").find(html))
        val docx = File(tmp.root, "lettre.docx")
        ZipOutputStream(docx.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("word/document.xml"))
            z.write("<w:document xmlns:w=\"x\"><w:body><w:p><w:r><w:t>Résiliation du contrat</w:t></w:r></w:p></w:body></w:document>".toByteArray())
            z.closeEntry()
        }
        assertEquals("Résiliation du contrat", TextSearch("resiliation").find(docx))
    }

    @Test fun unreadableFilesContainNothing() {
        assertNull(TextSearch("bonjour").find(file("faux.docx", "bonjour")))
        assertNull(TextSearch("bonjour").find(file("faux.pdf", "bonjour")))
        assertNull(TextSearch("bonjour").find(file("photo.jpg", "bonjour")))
        assertNull(TextSearch("bonjour").find(File(tmp.root, "absent.txt")))
    }
}
