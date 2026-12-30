package io.github.thomaszimmer13.xfiles.data.web

import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.a11y.DateFormatter
import io.github.thomaszimmer13.xfiles.a11y.FileTypeDescriber
import io.github.thomaszimmer13.xfiles.a11y.SizeFormatter
import io.github.thomaszimmer13.xfiles.data.source.fileItemOf
import io.github.thomaszimmer13.xfiles.domain.FileSorter
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import java.io.File
import java.net.URLEncoder

/**
 * Pages montrées à l'ordinateur. Faites d'abord pour un lecteur d'écran : un titre, un fil d'Ariane, un tableau avec ses
 * en-têtes (première colonne : le nom, qui nomme la ligne), des boutons dont le nom dit sur quoi ils agissent, une seule
 * zone d'annonce, et rien qui dépende de la souris. [text] lit les chaînes de l'app.
 */
class WebPage(private val text: (Int, Array<out Any>) -> String, private val sort: () -> SortOptions = { SortOptions() }) {
    enum class LoginProblem { WRONG, BLOCKED }

    private fun t(id: Int, vararg args: Any) = text(id, args)

    private fun esc(s: String) = buildString(s.length + 16) {
        s.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    private fun url(kind: String, volume: String, segments: List<String>) =
        "/$kind/" + (listOf(volume) + segments).joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun layout(title: String, body: String, script: Boolean = true) = """<!DOCTYPE html>
<html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(title)} - XFiles</title><link rel="stylesheet" href="/style.css">${if (script) "<script src=\"/app.js\" defer></script>" else ""}</head>
<body><main>
$body
</main></body></html>"""

    fun errorText(status: Int): String = t(
        when (status) {
            401 -> R.string.web_error_code
            404 -> R.string.web_error_missing
            409 -> R.string.web_error_exists
            507 -> R.string.web_error_space
            403 -> R.string.web_error_refused
            400 -> R.string.web_error_name
            else -> R.string.web_error
        },
    )

    fun login(problem: LoginProblem?): String {
        val message = when (problem) {
            LoginProblem.WRONG -> t(R.string.web_login_wrong)
            LoginProblem.BLOCKED -> t(R.string.web_login_blocked)
            null -> null
        }
        return layout(
            t(R.string.web_login_title),
            """<h1>${esc(t(R.string.web_login_title))}</h1>
${message?.let { "<p role=\"alert\" id=\"erreur\" class=\"error\">${esc(it)}</p>" }.orEmpty()}
<form method="post" action="/login">
<label for="code">${esc(t(R.string.web_login_label))}</label>
<input id="code" name="code" inputmode="numeric" autocomplete="off" maxlength="12" required autofocus${if (message != null) " aria-describedby=\"erreur\" aria-invalid=\"true\"" else ""}>
<button type="submit">${esc(t(R.string.web_login_button))}</button>
</form>""",
            script = false,
        )
    }

    fun home(volumes: List<WebFiles.Volume>): String = layout(
        t(R.string.web_home),
        "<h1 tabindex=\"-1\" id=\"titre\">${esc(t(R.string.web_home))}</h1>\n<p role=\"status\" id=\"annonce\"></p>\n<ul class=\"volumes\">" +
            volumes.joinToString("") { "<li><a href=\"${url("d", it.id, emptyList())}\">${esc(it.name)}</a></li>" } + "</ul>",
    )

    fun directory(place: WebFiles.Place, children: List<File>, canWrite: Boolean): String {
        val volume = place.volume
        val items = FileSorter.sort(children.map { fileItemOf(it) }, sort())
        val crumbs = buildString {
            append("<nav aria-label=\"${esc(t(R.string.web_crumbs))}\"><ol>")
            append("<li><a href=\"/\">${esc(t(R.string.web_home))}</a></li>")
            if (!place.isRoot) append("<li><a href=\"${url("d", volume.id, emptyList())}\">${esc(volume.name)}</a></li>")
            place.segments.dropLast(1).forEachIndexed { i, name ->
                append("<li><a href=\"${url("d", volume.id, place.segments.take(i + 1))}\">${esc(name)}</a></li>")
            }
            append("<li aria-current=\"page\">${esc(place.name)}</li></ol></nav>")
        }
        // Lus par le script : textes et adresse du dossier, sans rien écrire dans la page elle-même.
        val data = listOf(
            "dossier" to url("u", volume.id, place.segments), "chemin" to (listOf(volume.id) + place.segments).joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") },
            "envoi" to t(R.string.web_uploading), "recu" to t(R.string.web_uploaded), "echec" to t(R.string.web_failed), "corbeille" to t(R.string.web_trash_confirm),
            "jete" to t(R.string.web_trashed), "renommer" to t(R.string.web_rename_prompt), "renomme" to t(R.string.web_renamed), "cree" to t(R.string.web_created),
            "aucun" to t(R.string.web_no_file), "reseau" to t(R.string.web_offline),
        ).joinToString(" ") { (k, v) -> "data-$k=\"${esc(v)}\"" }
        val tools = if (!canWrite) "" else """
<section aria-labelledby="ajouter"><h2 id="ajouter">${esc(t(R.string.web_add))}</h2>
<form id="envoyer"><label for="fichiers">${esc(t(R.string.web_upload_label))}</label><input type="file" id="fichiers" multiple><button type="submit">${esc(t(R.string.web_upload_button))}</button></form>
<form id="creer"><label for="nom">${esc(t(R.string.web_folder_label))}</label><input id="nom" autocomplete="off" maxlength="200" required><button type="submit">${esc(t(R.string.action_create))}</button></form></section>"""
        val rows = items.joinToString("\n") { item ->
            val segments = place.segments + item.name
            val name = esc(item.name)
            val link = if (item.isDirectory) "<a href=\"${url("d", volume.id, segments)}\">$name</a>" else "<a href=\"${url("f", volume.id, segments)}\" download>$name</a>"
            val size = if (item.isDirectory) item.childCount?.let(io.github.thomaszimmer13.xfiles.a11y.FileDescriptions::itemCount).orEmpty() else SizeFormatter.short(item.sizeBytes)
            val date = if (item.lastModified > 0) DateFormatter.short(item.lastModified) else ""
            val path = esc(url("", volume.id, segments).removePrefix("//"))
            val actions = buildList {
                if (item.isDirectory) add("<a href=\"${url("z", volume.id, segments)}\" download aria-label=\"${esc(t(R.string.web_zip_of, item.name))}\">${esc(t(R.string.web_zip))}</a>")
                if (canWrite) {
                    add("<button type=\"button\" data-action=\"rename\" data-p=\"$path\" data-name=\"$name\" aria-label=\"${esc(t(R.string.web_rename_of, item.name))}\">${esc(t(R.string.action_rename))}</button>")
                    add("<button type=\"button\" data-action=\"trash\" data-p=\"$path\" data-name=\"$name\" aria-label=\"${esc(t(R.string.web_trash_of, item.name))}\">${esc(t(R.string.action_trash_short))}</button>")
                }
            }.joinToString(" ")
            "<tr><th scope=\"row\">$link</th><td>${esc(FileTypeDescriber.describe(item.name, item.isDirectory))}</td><td>${esc(size)}</td><td>${esc(date)}</td><td>$actions</td></tr>"
        }
        val table = if (items.isEmpty()) "<p>${esc(t(R.string.folder_empty))}</p>" else """<table><caption>${esc(t(R.string.web_caption, place.name, items.size))}</caption>
<thead><tr><th scope="col">${esc(t(R.string.sort_name))}</th><th scope="col">${esc(t(R.string.sort_type))}</th><th scope="col">${esc(t(R.string.sort_size))}</th><th scope="col">${esc(t(R.string.filters_period))}</th><th scope="col">${esc(t(R.string.web_actions))}</th></tr></thead>
<tbody>
$rows
</tbody></table>"""
        return layout(
            place.name,
            """$crumbs
<h1 tabindex="-1" id="titre" $data>${esc(place.name)}</h1>
<p role="status" id="annonce"></p>
$table$tools""",
        )
    }

    val css: ByteArray = """
:root{color-scheme:light dark}
body{font:1.05rem/1.5 system-ui,sans-serif;margin:0}
main{max-width:70rem;margin:auto;padding:1rem}
nav ol{list-style:none;padding:0;display:flex;flex-wrap:wrap;gap:.25rem}
nav li+li::before{content:"\203A";padding:0 .35rem}
h1{margin:.5rem 0}
table{border-collapse:collapse;width:100%}
caption{text-align:left;padding:.5rem 0}
th,td{text-align:left;padding:.5rem;border-bottom:1px solid #8888;font-weight:normal;overflow-wrap:anywhere}
thead th{font-weight:bold}
button,input{font:inherit;padding:.4rem .8rem;min-height:2.4rem}
form{margin:1rem 0;display:flex;flex-wrap:wrap;gap:.5rem;align-items:center}
.error{font-weight:bold}
.volumes{font-size:1.2rem;line-height:2.4}
:focus-visible{outline:3px solid #1a73e8;outline-offset:2px}
""".trimIndent().toByteArray()

    /** Envois un par un, sans rien garder en mémoire ; l'avancement est annoncé par paliers de 10 %. */
    val js: ByteArray = """
"use strict";
(function () {
  var title = document.getElementById("titre"), status = document.getElementById("annonce"), d = title.dataset;
  function say(text) { status.textContent = text; }
  function fill(text, name, n) { return text.replace("{nom}", function () { return name; }).replace("{n}", n); }
  function reload(text) { try { sessionStorage.setItem("annonce", text); } catch (e) {} location.reload(); }
  try {
    var kept = sessionStorage.getItem("annonce");
    if (kept) { sessionStorage.removeItem("annonce"); title.focus(); setTimeout(function () { say(kept); }, 300); }
  } catch (e) {}

  function act(action, values, done) {
    var body = new URLSearchParams(values);
    fetch("/a/" + action, { method: "POST", headers: { "X-XFiles": "1" }, body: body, credentials: "same-origin" }).then(function (r) {
      return r.text().then(function (text) { if (r.ok) reload(fill(done, text, "")); else say(text); });
    }).catch(function () { say(d.reseau); });
  }

  document.addEventListener("click", function (event) {
    var b = event.target.closest("button[data-action]");
    if (!b) return;
    var name = b.dataset.name;
    if (b.dataset.action === "trash") {
      if (confirm(fill(d.corbeille, name, ""))) act("trash", { p: b.dataset.p }, d.jete);
    } else {
      var next = prompt(fill(d.renommer, name, ""), name);
      if (next && next !== name) act("rename", { p: b.dataset.p, name: next }, d.renomme);
    }
  });

  var create = document.getElementById("creer");
  if (create) create.addEventListener("submit", function (event) {
    event.preventDefault();
    act("mkdir", { p: d.chemin, name: document.getElementById("nom").value }, d.cree);
  });

  var send = document.getElementById("envoyer");
  if (send) send.addEventListener("submit", function (event) {
    event.preventDefault();
    var files = Array.from(document.getElementById("fichiers").files), done = 0, failed = [], button = send.querySelector("button");
    if (!files.length) { say(d.aucun); return; }
    button.disabled = true;
    function finish() {
      var text = done ? fill(d.recu, "", done) : "";
      if (failed.length) text += " " + fill(d.echec, failed.join(", "), failed.length);
      if (done) reload(text.trim()); else { button.disabled = false; say(text.trim()); }
    }
    function next(i) {
      if (i >= files.length) { finish(); return; }
      var file = files[i], xhr = new XMLHttpRequest(), last = -1;
      xhr.open("PUT", d.dossier + "/" + encodeURIComponent(file.name));
      xhr.setRequestHeader("X-XFiles", "1");
      xhr.upload.onprogress = function (e) {
        var step = e.total ? Math.floor(e.loaded * 10 / e.total) * 10 : 0;
        if (step !== last) { last = step; say(fill(d.envoi, file.name, step)); }
      };
      xhr.onload = function () { if (xhr.status === 201) done++; else failed.push(file.name + " (" + xhr.responseText + ")"); next(i + 1); };
      xhr.onerror = function () { failed.push(file.name); next(i + 1); };
      xhr.send(file);
    }
    next(0);
  });
})();
""".trimIndent().toByteArray()
}
