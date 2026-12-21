/*
 * SendToTV — читалка документов (общая для ТВ и браузера).
 * Без синтаксиса новее ES2017: WebView на старых телевизорах бывает Chrome 60–80.
 *
 * PDF — pdf.js; DOCX — docx-preview; XLSX/XLS/ODS/CSV — SheetJS; Markdown — marked;
 * PPTX, ODT/ODP, EPUB, FB2, RTF, TXT, старые DOC — собственные лёгкие рендеры.
 */
(function () {
  "use strict";
  var params = new URLSearchParams(location.search);
  var id = params.get("id");
  var TV = params.get("tv") === "1";
  if (TV) document.body.classList.add("tv");
  var doc = document.getElementById("doc");
  var zoom = 1;
  var pdfState = null;

  function $(s) { return document.querySelector(s); }
  function hideLoader() {
    var o = document.getElementById("loaderOverlay");
    if (!o) return;
    o.style.transition = "opacity .3s"; o.style.opacity = 0;
    setTimeout(function () { o.remove(); }, 320);
  }
  function status(text) { hideLoader(); statusRaw(text); }
  function statusRaw(text) { doc.innerHTML = '<div id="status"></div>'; $("#status").textContent = text; }
  function esc(s) { return String(s).replace(/[&<>"']/g, function (c) { return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]; }); }
  function ext(name) { var i = name.lastIndexOf("."); return i < 0 ? "" : name.slice(i + 1).toLowerCase(); }

  function loadScript(src) {
    return new Promise(function (ok, fail) {
      var s = document.createElement("script");
      s.src = src; s.onload = ok; s.onerror = function () { fail(new Error("не удалось загрузить " + src)); };
      document.head.appendChild(s);
    });
  }

  function humanSize(b) {
    if (b < 1024) return b + " Б";
    var kb = b / 1024; if (kb < 1024) return kb.toFixed(0) + " КБ";
    var mb = kb / 1024; if (mb < 1024) return mb.toFixed(1) + " МБ";
    return (mb / 1024).toFixed(2) + " ГБ";
  }

  /** Текст: UTF-8 (строго) → UTF-16 по BOM → windows-1251. */
  function decodeText(buf) {
    var u8 = new Uint8Array(buf);
    if (u8[0] === 0xFF && u8[1] === 0xFE) return new TextDecoder("utf-16le").decode(u8.subarray(2));
    if (u8[0] === 0xFE && u8[1] === 0xFF) return new TextDecoder("utf-16be").decode(u8.subarray(2));
    try { return new TextDecoder("utf-8", { fatal: true }).decode(u8).replace(/^﻿/, ""); }
    catch (e) { return new TextDecoder("windows-1251").decode(u8); }
  }

  function setZoom(z) {
    zoom = Math.max(0.5, Math.min(3, z));
    document.documentElement.style.setProperty("--zoom", zoom);
    if (pdfState) pdfState.relayout();
    var dw = document.querySelector(".docx-wrapper");
    if (dw) dw.style.zoom = zoom;
    document.querySelectorAll(".slide-wrap").forEach(function (w) { w.style.zoom = zoom; });
  }

  // ---------------- запуск ----------------

  async function main() {
    if (!id) { status("Не указан документ"); window.viewerReady = true; return; }
    var meta;
    try {
      var r = await fetch("/api/files/" + encodeURIComponent(id));
      if (!r.ok) throw new Error("HTTP " + r.status);
      meta = await r.json();
    } catch (e) { status("Документ не найден. Возможно, он уже удалён."); window.viewerReady = true; return; }

    document.title = (meta.title || meta.name) + " — SendToTV";
    $("#name").textContent = meta.title || meta.name;
    $("#sub").textContent = [meta.subtitle, humanSize(meta.sizeBytes || 0)].filter(Boolean).join(" • ");
    $("#download").href = "/api/files/" + id + "/raw?download=1";
    $("#showTv").onclick = function () {
      // сеанс берём у основной вкладки этого устройства (на ТВ управляет одно устройство)
      fetch("/api/files/" + id + "/show", { method: "POST", headers: { "X-Session": localStorage.getItem("sendtotv.token") || "" } })
        .then(function (r) { if (!r.ok) alert(r.status === 423 ? "Телевизором сейчас управляет другое устройство" : "Откройте SendToTV в соседней вкладке, чтобы управлять телевизором"); });
    };
    $("#zoomIn").onclick = function () { setZoom(zoom + 0.15); };
    $("#zoomOut").onclick = function () { setZoom(zoom - 0.15); };

    var e = ext(meta.name);
    var lt = document.querySelector(".loader-title");
    if (lt) {
      lt.textContent = "Открываю " + (meta.title || meta.name);
      var sub = document.createElement("div"); sub.className = "loader-sub";
      sub.textContent = e.toUpperCase() + " • " + humanSize(meta.sizeBytes || 0);
      lt.parentNode.appendChild(sub);
    }
    try {
      var buf = await (await fetch("/api/files/" + id + "/raw")).arrayBuffer();
      var renderer = RENDERERS[e] || renderText;
      doc.innerHTML = "";
      await renderer(buf, e);
      hideLoader();
    } catch (err) {
      console.error(err);
      status("Не удалось открыть документ: " + (err && err.message ? err.message : err) +
        "\nСкачайте файл и откройте его на компьютере.");
    }
    window.viewerReady = true;  // для заглушки загрузки на ТВ
    if (TV) setTimeout(function () { var h = $("#tvhint"); h.style.opacity = 0; }, 6000);
  }

  // ---------------- PDF ----------------

  async function renderPdf(buf) {
    await loadScript("/lib/pdf.min.js");
    var pdfjsLib = window.pdfjsLib;
    pdfjsLib.GlobalWorkerOptions.workerSrc = "/lib/pdf.worker.min.js";
    var pdf = await pdfjsLib.getDocument({ data: new Uint8Array(buf), isEvalSupported: false }).promise;
    var pages = [];
    var base = null;
    for (var i = 1; i <= pdf.numPages; i++) {
      var div = document.createElement("div");
      div.className = "page pdf-page";
      div.dataset.n = i;
      doc.appendChild(div);
      pages.push({ div: div, n: i, rendered: 0 });
    }
    var first = await pdf.getPage(1);
    base = first.getViewport({ scale: 1 });

    function targetWidth() { return Math.min(doc.clientWidth - 32, (TV ? 1100 : 980) * zoom); }

    function layout() {
      var w = targetWidth();
      pages.forEach(function (p) { p.div.style.width = w + "px"; p.div.style.height = (w * base.height / base.width) + "px"; });
    }

    async function draw(p) {
      var w = targetWidth();
      if (p.rendered === w) return;
      p.rendered = w;
      var page = await pdf.getPage(p.n);
      var vp1 = page.getViewport({ scale: 1 });
      var scale = w / vp1.width * (window.devicePixelRatio || 1);
      var vp = page.getViewport({ scale: scale });
      var canvas = document.createElement("canvas");
      canvas.width = vp.width; canvas.height = vp.height;
      await page.render({ canvasContext: canvas.getContext("2d"), viewport: vp }).promise;
      p.div.style.height = "auto";
      p.div.innerHTML = "";
      p.div.appendChild(canvas);
    }

    var io = new IntersectionObserver(function (entries) {
      entries.forEach(function (en) {
        if (en.isIntersecting) draw(pages[Number(en.target.dataset.n) - 1]);
      });
    }, { rootMargin: "800px 0px" });
    layout();
    pages.forEach(function (p) { io.observe(p.div); });

    pdfState = {
      pages: pages,
      relayout: function () { layout(); pages.forEach(function (p) { p.rendered = 0; io.unobserve(p.div); io.observe(p.div); }); }
    };
    $("#sub").textContent = pdf.numPages + " стр. • " + $("#sub").textContent;
    window.addEventListener("scroll", updatePageIndicator);
  }

  var indTimer = null;
  function updatePageIndicator() {
    if (!pdfState) return;
    var mid = window.scrollY + window.innerHeight / 3, cur = 1;
    pdfState.pages.forEach(function (p) { if (p.div.offsetTop <= mid) cur = p.n; });
    var el = $("#pageInd");
    el.textContent = cur + " / " + pdfState.pages.length;
    el.style.display = "block";
    clearTimeout(indTimer);
    indTimer = setTimeout(function () { el.style.display = "none"; }, 1500);
  }

  // ---------------- DOCX ----------------

  async function renderDocx(buf) {
    await loadScript("/lib/docx-preview.min.js");
    var holder = document.createElement("div");
    doc.appendChild(holder);
    await window.docx.renderAsync(buf, holder, null, {
      className: "docx", inWrapper: true, ignoreWidth: false, breakPages: true,
      experimental: true, useBase64URL: true, renderHeaders: true, renderFooters: true
    });
    // страницы шире экрана — подгоняем масштаб
    var sec = holder.querySelector("section.docx");
    if (sec && sec.offsetWidth > doc.clientWidth - 20) setZoom((doc.clientWidth - 20) / sec.offsetWidth);
  }

  // ---------------- таблицы ----------------

  async function renderSheet(buf, e) {
    await loadScript("/lib/xlsx.full.min.js");
    var wb;
    if (e === "csv" || e === "tsv") {
      wb = window.XLSX.read(decodeText(buf), { type: "string", FS: e === "tsv" ? "\t" : undefined });
    } else {
      wb = window.XLSX.read(new Uint8Array(buf), { type: "array", cellDates: true });
    }
    var tabs = document.createElement("div");
    tabs.className = "tabs";
    var holder = document.createElement("div");
    holder.className = "sheet";
    doc.appendChild(tabs); doc.appendChild(holder);
    function show(name, btn) {
      tabs.querySelectorAll("button").forEach(function (b) { b.classList.remove("active"); });
      if (btn) btn.classList.add("active");
      holder.innerHTML = window.XLSX.utils.sheet_to_html(wb.Sheets[name], { header: "", footer: "" });
    }
    wb.SheetNames.forEach(function (n, i) {
      var b = document.createElement("button");
      b.textContent = n;
      b.onclick = function () { show(n, b); };
      tabs.appendChild(b);
      if (i === 0) show(n, b);
    });
    if (wb.SheetNames.length < 2) tabs.style.display = "none";
  }

  // ---------------- PPTX ----------------

  var EMU = 12700; // EMU в 1pt

  async function renderPptx(buf) {
    var zip = await JSZip.loadAsync(buf);
    var pres = await zip.file("ppt/presentation.xml").async("string");
    var sz = /<p:sldSz[^>]*cx="(\d+)"[^>]*cy="(\d+)"/.exec(pres);
    var W = sz ? Number(sz[1]) : 12192000, H = sz ? Number(sz[2]) : 6858000;
    var presRels = await zip.file("ppt/_rels/presentation.xml.rels").async("string");
    var rels = parseRels(presRels);
    var ids = []; var re = /<p:sldId [^>]*r:id="([^"]+)"/g, m;
    while ((m = re.exec(pres))) ids.push(m[1]);
    var targetW = Math.min(doc.clientWidth - 32, TV ? 1100 : 980);
    var k = targetW / W;
    for (var i = 0; i < ids.length; i++) {
      var path = "ppt/" + rels[ids[i]].replace(/^\/?ppt\//, "");
      var xml = await zip.file(path).async("string");
      var relPath = path.replace(/slides\/(slide\d+\.xml)$/, "slides/_rels/$1.rels");
      var srels = zip.file(relPath) ? parseRels(await zip.file(relPath).async("string")) : {};
      var wrap = document.createElement("div");
      wrap.className = "slide-wrap";
      var slide = document.createElement("div");
      slide.className = "slide";
      slide.style.width = targetW + "px"; slide.style.height = (H * k) + "px";
      var bg = /<p:bg>[\s\S]*?<a:srgbClr val="([0-9A-Fa-f]{6})"/.exec(xml);
      if (bg) slide.style.background = "#" + bg[1];
      await drawShapes(zip, xml, srels, slide, k, path);
      wrap.appendChild(slide);
      var no = document.createElement("div"); no.className = "slide-no"; no.textContent = (i + 1) + " / " + ids.length;
      wrap.appendChild(no);
      doc.appendChild(wrap);
    }
    if (!ids.length) status("В презентации нет слайдов");
  }

  function parseRels(xml) {
    var out = {}, re = /<Relationship [^>]*Id="([^"]+)"[^>]*Target="([^"]+)"/g, m;
    while ((m = re.exec(xml))) out[m[1]] = m[2];
    re = /<Relationship [^>]*Target="([^"]+)"[^>]*Id="([^"]+)"/g;
    while ((m = re.exec(xml))) out[m[2]] = m[1];
    return out;
  }

  function resolvePath(base, rel) {
    var parts = base.split("/"); parts.pop();
    rel.split("/").forEach(function (seg) { if (seg === "..") parts.pop(); else if (seg !== ".") parts.push(seg); });
    return parts.join("/");
  }

  async function drawShapes(zip, xml, rels, slide, k, path) {
    var dom = new DOMParser().parseFromString(xml, "application/xml");
    var all = dom.getElementsByTagName("*");
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (el.localName !== "sp" && el.localName !== "pic") continue;
      var off = first(el, "off"), ext = first(el, "ext");
      if (!off || !ext) continue;
      var x = Number(off.getAttribute("x")) * k, y = Number(off.getAttribute("y")) * k;
      var w = Number(ext.getAttribute("cx")) * k, h = Number(ext.getAttribute("cy")) * k;
      if (el.localName === "pic") {
        var blip = first(el, "blip");
        var rid = blip && (blip.getAttribute("r:embed") || blip.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed"));
        if (!rid || !rels[rid]) continue;
        var f = zip.file(resolvePath(path, rels[rid]));
        if (!f) continue;
        var img = document.createElement("img");
        img.className = "sp";
        img.src = URL.createObjectURL(await f.async("blob"));
        place(img, x, y, w, h);
        slide.appendChild(img);
      } else {
        var paras = el.getElementsByTagNameNS("*", "p");
        var fill = /<a:solidFill><a:srgbClr val="([0-9A-Fa-f]{6})"/.exec(new XMLSerializer().serializeToString(first(el, "spPr") || el));
        var box = document.createElement("div");
        box.className = "sp";
        place(box, x, y, w, h);
        if (fill) box.style.background = "#" + fill[1];
        var html = "";
        for (var p = 0; p < paras.length; p++) {
          if (paras[p].namespaceURI && paras[p].namespaceURI.indexOf("drawingml") < 0) continue;
          var runs = paras[p].getElementsByTagNameNS("*", "r"), line = "";
          for (var r = 0; r < runs.length; r++) {
            var t = first(runs[r], "t"); if (!t) continue;
            var rPr = first(runs[r], "rPr"), style = "";
            if (rPr) {
              if (rPr.getAttribute("sz")) style += "font-size:" + (Number(rPr.getAttribute("sz")) / 100 * EMU * k) + "px;";
              if (rPr.getAttribute("b") === "1") style += "font-weight:bold;";
              if (rPr.getAttribute("i") === "1") style += "font-style:italic;";
              var c = first(rPr, "srgbClr"); if (c) style += "color:#" + c.getAttribute("val") + ";";
            }
            line += '<span style="' + style + '">' + esc(t.textContent) + "</span>";
          }
          var algn = (first(paras[p], "pPr") || { getAttribute: function () { return null; } }).getAttribute("algn");
          var ta = algn === "ctr" ? "center" : algn === "r" ? "right" : "left";
          html += '<p style="text-align:' + ta + ';font-size:' + (18 * EMU * k) + 'px">' + (line || "&nbsp;") + "</p>";
        }
        if (!html && !fill) continue;
        box.innerHTML = html;
        slide.appendChild(box);
      }
    }
  }

  function first(el, local) { var l = el.getElementsByTagNameNS("*", local); return l.length ? l[0] : null; }
  function place(el, x, y, w, h) { el.style.left = x + "px"; el.style.top = y + "px"; el.style.width = w + "px"; el.style.height = h + "px"; }

  // ---------------- ODT / ODP ----------------

  async function renderOdf(buf, e) {
    var zip = await JSZip.loadAsync(buf);
    var xml = await zip.file("content.xml").async("string");
    var dom = new DOMParser().parseFromString(xml, "application/xml");
    var prose = document.createElement("div");
    prose.className = "prose";
    var body = dom.getElementsByTagNameNS("*", e === "odp" ? "presentation" : "text")[0] || dom.documentElement;
    var html = "";
    (function walk(node) {
      for (var c = node.firstChild; c; c = c.nextSibling) {
        if (c.nodeType !== 1) continue;
        var n = c.localName;
        if (n === "h") html += "<h2>" + esc(c.textContent) + "</h2>";
        else if (n === "p") html += "<p>" + (esc(c.textContent) || "&nbsp;") + "</p>";
        else if (n === "page") { html += '<hr><div class="slide-no">Слайд</div>'; walk(c); }
        else if (n === "table") html += odfTable(c);
        else walk(c);
      }
    })(body);
    prose.innerHTML = html || "<p>Документ пуст</p>";
    doc.appendChild(prose);
  }

  function odfTable(t) {
    var rows = t.getElementsByTagNameNS("*", "table-row"), out = "<table>";
    for (var i = 0; i < rows.length && i < 500; i++) {
      out += "<tr>";
      var cells = rows[i].getElementsByTagNameNS("*", "table-cell");
      for (var j = 0; j < cells.length && j < 50; j++) out += "<td>" + esc(cells[j].textContent) + "</td>";
      out += "</tr>";
    }
    return out + "</table>";
  }

  // ---------------- EPUB ----------------

  async function renderEpub(buf) {
    var zip = await JSZip.loadAsync(buf);
    var container = await zip.file("META-INF/container.xml").async("string");
    var opfPath = /full-path="([^"]+)"/.exec(container)[1];
    var opf = new DOMParser().parseFromString(await zip.file(opfPath).async("string"), "application/xml");
    var manifest = {};
    Array.prototype.forEach.call(opf.getElementsByTagNameNS("*", "item"), function (it) {
      manifest[it.getAttribute("id")] = { href: it.getAttribute("href"), type: it.getAttribute("media-type") };
    });
    var spine = Array.prototype.map.call(opf.getElementsByTagNameNS("*", "itemref"), function (r) { return r.getAttribute("idref"); });
    var prose = document.createElement("div");
    prose.className = "prose";
    doc.appendChild(prose);
    for (var i = 0; i < spine.length; i++) {
      var item = manifest[spine[i]];
      if (!item) continue;
      var path = resolvePath(opfPath, decodeURIComponent(item.href));
      var f = zip.file(path);
      if (!f) continue;
      var html = await f.async("string");
      var d = new DOMParser().parseFromString(html, /xhtml|xml/.test(item.type) ? "application/xhtml+xml" : "text/html");
      if (d.getElementsByTagName("parsererror").length) d = new DOMParser().parseFromString(html, "text/html");
      var body = d.body || d.getElementsByTagName("body")[0];
      if (!body) continue;
      // картинки → blob URL, скрипты и стили — прочь
      var imgs = body.querySelectorAll("img, image");
      for (var j = 0; j < imgs.length; j++) {
        var src = imgs[j].getAttribute("src") || imgs[j].getAttribute("xlink:href") || imgs[j].getAttribute("href");
        if (!src) continue;
        var imgFile = zip.file(resolvePath(path, decodeURIComponent(src.split("#")[0])));
        if (!imgFile) continue;
        var url = URL.createObjectURL(await imgFile.async("blob"));
        if (imgs[j].localName === "image") {
          var im = document.createElement("img"); im.src = url; imgs[j].closest("svg") ? imgs[j].closest("svg").replaceWith(im) : imgs[j].replaceWith(im);
        } else imgs[j].setAttribute("src", url);
      }
      body.querySelectorAll("script, style, link").forEach(function (n) { n.remove(); });
      var ch = document.createElement("div");
      ch.className = i ? "chapter" : "";
      ch.innerHTML = body.innerHTML;
      prose.appendChild(ch);
    }
  }

  // ---------------- FB2 ----------------

  async function renderFb2(buf) {
    var text = decodeXml(buf);
    var d = new DOMParser().parseFromString(text, "application/xml");
    var binaries = {};
    Array.prototype.forEach.call(d.getElementsByTagNameNS("*", "binary"), function (b) {
      binaries[b.getAttribute("id")] = "data:" + (b.getAttribute("content-type") || "image/jpeg") + ";base64," + b.textContent.replace(/\s+/g, "");
    });
    var prose = document.createElement("div");
    prose.className = "prose";
    var html = "";
    var cover = d.getElementsByTagNameNS("*", "coverpage")[0];
    if (cover) {
      var ci = cover.getElementsByTagNameNS("*", "image")[0];
      var href = ci && (ci.getAttribute("l:href") || ci.getAttribute("xlink:href") || ci.getAttributeNS("http://www.w3.org/1999/xlink", "href"));
      if (href && binaries[href.slice(1)]) html += '<p style="text-align:center"><img src="' + binaries[href.slice(1)] + '"></p>';
    }
    var bodies = d.getElementsByTagNameNS("*", "body");
    function conv(node) {
      var out = "";
      for (var c = node.firstChild; c; c = c.nextSibling) {
        if (c.nodeType === 3) { out += esc(c.textContent); continue; }
        if (c.nodeType !== 1) continue;
        switch (c.localName) {
          case "title": out += "<h2>" + conv(c) + "</h2>"; break;
          case "subtitle": out += "<h3>" + conv(c) + "</h3>"; break;
          case "p": out += "<p>" + conv(c) + "</p>"; break;
          case "empty-line": out += "<br>"; break;
          case "emphasis": out += "<em>" + conv(c) + "</em>"; break;
          case "strong": out += "<strong>" + conv(c) + "</strong>"; break;
          case "epigraph": case "cite": out += "<blockquote>" + conv(c) + "</blockquote>"; break;
          case "poem": case "stanza": out += '<div style="margin:1em 2em">' + conv(c) + "</div>"; break;
          case "v": out += "<div>" + conv(c) + "</div>"; break;
          case "section": out += '<div class="chapter">' + conv(c) + "</div>"; break;
          case "image":
            var h = c.getAttribute("l:href") || c.getAttribute("xlink:href") || c.getAttributeNS("http://www.w3.org/1999/xlink", "href");
            if (h && binaries[h.slice(1)]) out += '<p style="text-align:center"><img src="' + binaries[h.slice(1)] + '"></p>';
            break;
          default: out += conv(c);
        }
      }
      return out;
    }
    for (var i = 0; i < bodies.length; i++) html += conv(bodies[i]);
    prose.innerHTML = html || "<p>Книга пуста</p>";
    doc.appendChild(prose);
  }

  function decodeXml(buf) {
    var head = new TextDecoder("latin1").decode(new Uint8Array(buf, 0, Math.min(200, buf.byteLength)));
    var m = /encoding=["']([\w-]+)["']/.exec(head);
    if (m) { try { return new TextDecoder(m[1]).decode(buf); } catch (e) { } }
    return decodeText(buf);
  }

  // ---------------- текст, markdown, html, rtf ----------------

  async function renderText(buf, e) {
    var text = decodeText(buf);
    var prose = document.createElement("div");
    prose.className = "prose";
    if (e === "json") { try { text = JSON.stringify(JSON.parse(text), null, 2); } catch (x) { } }
    var pre = document.createElement("pre");
    pre.className = "plain";
    pre.textContent = text.length > 3000000 ? text.slice(0, 3000000) + "\n\n… (файл обрезан для просмотра)" : text;
    prose.appendChild(pre);
    doc.appendChild(prose);
  }

  async function renderMarkdown(buf) {
    await loadScript("/lib/marked.min.js");
    var prose = document.createElement("div");
    prose.className = "prose";
    // marked не чистит HTML — убираем скрипты и обработчики
    var html = window.marked.parse(decodeText(buf));
    var tmp = new DOMParser().parseFromString(html, "text/html");
    tmp.querySelectorAll("script, iframe, object, embed").forEach(function (n) { n.remove(); });
    tmp.querySelectorAll("*").forEach(function (n) {
      Array.prototype.slice.call(n.attributes).forEach(function (a) { if (/^on/i.test(a.name)) n.removeAttribute(a.name); });
    });
    prose.innerHTML = tmp.body.innerHTML;
    doc.appendChild(prose);
  }

  async function renderHtml(buf) {
    var frame = document.createElement("iframe");
    frame.setAttribute("sandbox", "");  // без скриптов
    frame.style.cssText = "width:100%;max-width:1000px;display:block;margin:0 auto;height:80vh;border:0;background:#fff;border-radius:6px";
    frame.srcdoc = decodeText(buf);
    doc.appendChild(frame);
  }

  async function renderRtf(buf) {
    var src = new TextDecoder("latin1").decode(buf);
    var cp = /\\ansicpg(\d+)/.exec(src);
    var dec = new TextDecoder(cp && cp[1] === "1251" ? "windows-1251" : "windows-1252");
    var out = "", i = 0, depth = 0, skip = [];
    var skipWords = /^(fonttbl|colortbl|stylesheet|info|pict|header|footer|\*)$/;
    while (i < src.length) {
      var ch = src[i];
      if (ch === "{") { depth++; i++; continue; }
      if (ch === "}") { if (skip.length && skip[skip.length - 1] === depth) skip.pop(); depth--; i++; continue; }
      if (ch === "\\") {
        var m = /^\\([a-z]+)(-?\d+)? ?|^\\'([0-9a-f]{2})|^\\(.)/i.exec(src.slice(i, i + 40));
        if (!m) { i++; continue; }
        i += m[0].length;
        if (skip.length) continue;
        if (m[1]) {
          if (skipWords.test(m[1])) { skip.push(depth); continue; }
          if (m[1] === "par" || m[1] === "line") out += "\n";
          else if (m[1] === "tab") out += "\t";
          else if (m[1] === "u") { var n = Number(m[2]); out += String.fromCharCode(n < 0 ? n + 65536 : n); if (src[i] === "?") i++; }
        } else if (m[3]) out += dec.decode(new Uint8Array([parseInt(m[3], 16)]));
        else if (m[4] === "*") skip.push(depth);
        else if (m[4]) out += m[4];
        continue;
      }
      if (!skip.length && ch !== "\r" && ch !== "\n") out += ch;
      i++;
    }
    var prose = document.createElement("div");
    prose.className = "prose";
    prose.innerHTML = out.split("\n").map(function (l) { return "<p>" + (esc(l) || "&nbsp;") + "</p>"; }).join("");
    doc.appendChild(prose);
  }

  /** Старые .doc/.ppt: извлекаем текст (UTF-16LE и 8-битные фрагменты) — упрощённый просмотр. */
  async function renderLegacy(buf, e) {
    var u8 = new Uint8Array(buf), parts = [], cur = "";
    for (var i = 0; i + 1 < u8.length; i += 2) {
      var c = u8[i] | (u8[i + 1] << 8);
      var ok = (c >= 32 && c < 0xD800 && c !== 0xFFFF) || c === 13 || c === 10 || c === 9;
      if (ok) cur += c === 13 ? "\n" : String.fromCharCode(c);
      else { if (cur.length > 20 && /[Ѐ-ӿA-Za-z]{3}/.test(cur)) parts.push(cur); cur = ""; }
    }
    if (cur.length > 20) parts.push(cur);
    var text = parts.filter(function (p) { return !/[一-鿿가-힯]{4}/.test(p); }).join("\n");
    var note = document.createElement("div");
    note.className = "notice";
    note.textContent = "Старый формат ." + e + " показан упрощённо (только текст). Для полного вида сохраните файл как ." + e + "x.";
    doc.appendChild(note);
    var prose = document.createElement("div");
    prose.className = "prose";
    prose.innerHTML = text ? text.split("\n").map(function (l) { return "<p>" + esc(l) + "</p>"; }).join("") : "<p>Текст не найден.</p>";
    doc.appendChild(prose);
  }

  var RENDERERS = {
    pdf: renderPdf, docx: renderDocx, docm: renderDocx,
    xlsx: renderSheet, xlsm: renderSheet, xls: renderSheet, ods: renderSheet, csv: renderSheet, tsv: renderSheet,
    pptx: renderPptx, odt: renderOdf, odp: renderOdf, epub: renderEpub, fb2: renderFb2,
    md: renderMarkdown, markdown: renderMarkdown, html: renderHtml, htm: renderHtml, rtf: renderRtf,
    doc: renderLegacy, ppt: renderLegacy
  };

  // ---------------- управление (пульт ТВ / клавиатура) ----------------

  function scrollStep(frac) { window.scrollBy({ top: window.innerHeight * frac, behavior: "smooth" }); }

  function pageStep(dir) {
    var pages = document.querySelectorAll(".pdf-page, .docx-wrapper > section, .slide-wrap");
    if (!pages.length) { scrollStep(dir * 0.9); return; }
    var y = window.scrollY + 10, target = null;
    for (var i = 0; i < pages.length; i++) {
      var top = pages[i].getBoundingClientRect().top + window.scrollY;
      if (dir > 0 && top > y + 20) { target = top; break; }
      if (dir < 0 && top < y - 20) target = top;
    }
    if (target === null) target = dir > 0 ? document.body.scrollHeight : 0;
    window.scrollTo({ top: target - 16, behavior: "smooth" });
  }

  var zoomCycle = [1, 1.35, 1.7];
  window.viewerCmd = function (cmd) {
    switch (cmd) {
      case "up": scrollStep(-0.25); break;
      case "down": scrollStep(0.25); break;
      case "next": pageStep(1); break;
      case "prev": pageStep(-1); break;
      case "zoomIn": setZoom(zoom + 0.15); break;
      case "zoomOut": setZoom(zoom - 0.15); break;
      case "zoomCycle":
        var i = zoomCycle.indexOf(Math.round(zoom * 100) / 100);
        setZoom(zoomCycle[(i + 1) % zoomCycle.length]); break;
      case "top": window.scrollTo({ top: 0, behavior: "smooth" }); break;
      case "bottom": window.scrollTo({ top: document.body.scrollHeight, behavior: "smooth" }); break;
    }
    var h = $("#tvhint"); if (h) h.style.opacity = 0;
  };

  document.addEventListener("keydown", function (e) {
    if (e.target && /input|textarea/i.test(e.target.tagName)) return;
    var map = { ArrowUp: "up", ArrowDown: "down", ArrowRight: "next", ArrowLeft: "prev", PageDown: "next", PageUp: "prev",
      "+": "zoomIn", "=": "zoomIn", "-": "zoomOut", Home: "top", End: "bottom" };
    if (TV && (e.key === "Enter" || e.keyCode === 23)) { window.viewerCmd("zoomCycle"); e.preventDefault(); return; }
    var cmd = map[e.key];
    if (cmd) { window.viewerCmd(cmd); e.preventDefault(); }
  });

  main();
})();
