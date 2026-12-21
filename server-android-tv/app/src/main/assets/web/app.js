/* SendToTV — веб-клиент (открывается с любого устройства в сети по адресу ТВ). */
(function () {
  "use strict";

  var CATS = [
    { id: "photos", name: "Фото", one: "Фото" },
    { id: "videos", name: "Видео", one: "Видео" },
    { id: "audio", name: "Музыка", one: "Аудио" },
    { id: "documents", name: "Документы", one: "Документ" },
    { id: "apps", name: "Приложения", one: "APK" },
    { id: "links", name: "Ссылки", one: "Ссылка" }
  ];
  var CAT = {}; CATS.forEach(function (c) { CAT[c.id] = c; });

  var state = { view: "home", items: [], status: null, playerTimer: null, lastPlayer: null };
  var $ = function (s) { return document.querySelector(s); };

  // ---------------- утилиты ----------------

  function esc(s) { return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) { return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]; }); }
  function icon(name, cls) { return '<svg' + (cls ? ' class="' + cls + '"' : "") + '><use href="#i-' + name + '"/></svg>'; }
  function humanSize(b) {
    if (!b) return "0 Б";
    if (b < 1024) return b + " Б";
    var kb = b / 1024; if (kb < 1024) return kb.toFixed(0) + " КБ";
    var mb = kb / 1024; if (mb < 1024) return mb.toFixed(1).replace(".", document.documentElement.lang === "en" ? "." : ",") + " МБ";
    return (mb / 1024).toFixed(2).replace(".", document.documentElement.lang === "en" ? "." : ",") + " ГБ";
  }
  function dur(ms) {
    var s = Math.max(0, Math.floor(ms / 1000)), h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
    return (h ? h + ":" + String(m).padStart(2, "0") : m) + ":" + String(x).padStart(2, "0");
  }
  function plural(n, a, b, c) { if (document.documentElement.lang === "en") return n + " " + (n === 1 ? a : c); var m10 = n % 10, m100 = n % 100; return n + " " + (m10 === 1 && m100 !== 11 ? a : m10 >= 2 && m10 <= 4 && (m100 < 10 || m100 >= 20) ? b : c); }
  function toast(text, err) {
    var t = document.createElement("div");
    t.className = "toast" + (err ? " err" : "");
    t.textContent = text;
    $("#toasts").appendChild(t);
    setTimeout(function () { t.style.transition = "opacity .3s"; t.style.opacity = 0; setTimeout(function () { t.remove(); }, 300); }, 3200);
  }

  // ---------------- сеанс: управляет одно устройство ----------------

  var session = {
    token: null, busy: false, holder: null, replaced: false, pingTimer: null, retryTimer: null,
    clientId: (function () {
      var k = "sendtotv.clientId", v = localStorage.getItem(k);
      if (!v) { v = Math.random().toString(36).slice(2) + Date.now().toString(36); localStorage.setItem(k, v); }
      return v;
    })(),
    deviceName: (function () {
      var ua = navigator.userAgent, os = "устройство";
      if (/iPhone/.test(ua)) os = "iPhone"; else if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) os = "iPad";
      else if (/Android/.test(ua)) os = "Android"; else if (/Windows/.test(ua)) os = "Windows"; else if (/Mac OS/.test(ua)) os = "Mac"; else if (/Linux/.test(ua)) os = "Linux";
      var br = /Edg\//.test(ua) ? "Edge" : /YaBrowser/.test(ua) ? "Яндекс" : /OPR\//.test(ua) ? "Opera" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "браузер";
      return br + " на " + os;
    })()
  };

  async function acquire(takeover) {
    clearTimeout(session.retryTimer);
    if (session.takenOver && takeover !== true) { renderSession(); return; }
    try {
      var r = await fetch("/api/session", { method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ clientId: session.clientId, name: session.deviceName, takeover: takeover === true }) });
      var j = await r.json();
      if (r.ok && j.token) {
        session.token = j.token; session.busy = false; session.replaced = false; session.holder = null; session.takenOver = false;
        localStorage.setItem("sendtotv.token", j.token);  // для читалки, открытой в соседней вкладке
        clearInterval(session.pingTimer);
        session.pingTimer = setInterval(ping, 5000);
      } else {
        session.token = null; session.busy = true; session.holder = j.holder || "другое устройство";
        session.retryTimer = setTimeout(acquire, 3000);  // освободится — подключимся сами
      }
    } catch (e) { session.retryTimer = setTimeout(acquire, 3000); }
    renderSession();
  }

  async function ping() {
    if (!session.token) return;
    try {
      var r = await fetch("/api/session", { headers: { "X-Session": session.token, "X-Client": session.clientId } });
      var j = await r.json();
      if (!j.valid) lostSession(j);
    } catch (e) { /* ТВ недоступен — status() покажет */ }
  }

  function lostSession(j) {
    session.token = null;
    clearInterval(session.pingTimer);
    if (j && j.takenOver) {
      // управление забрали кнопкой «Взять управление» — не забираем его обратно автоматически
      session.takenOver = true; session.busy = true; session.holder = j.holder;
    } else if (j && j.sameDevice) {
      // это же устройство открыло SendToTV в другой вкладке — не перетягиваем сеанс туда-сюда
      session.replaced = true; session.busy = true; session.holder = null;
    } else {
      session.busy = !!(j && j.busy); session.holder = j && j.holder;
      session.retryTimer = setTimeout(acquire, session.busy ? 3000 : 100);
    }
    renderSession();
  }

  function renderSession() {
    var b = $("#sessionBanner");
    if (!b) {
      b = document.createElement("div");
      b.id = "sessionBanner"; b.className = "session-banner";
      $("main").insertBefore(b, $("main").firstChild);
    }
    document.body.classList.toggle("readonly", !session.token);
    if (session.token) { b.hidden = true; return; }
    b.hidden = false;
    if (session.replaced) {
      b.innerHTML = icon("tv") + '<div><b>SendToTV открыт в другой вкладке или окне</b><br>На одном устройстве работает один сеанс.</div>' +
        '<button class="btn primary small" id="takeBack">Продолжить здесь</button>';
      $("#takeBack").onclick = acquire;
    } else if (session.busy) {
      b.innerHTML = icon("tv") + "<div><b>" + (session.takenOver ? "Управление перешло к «" : "Телевизором сейчас управляет «") + esc(session.holder) + "»</b><br>" +
        "Файлы можно смотреть. " + (session.takenOver ? "" : "Когда то устройство отключится, подключение произойдёт само.") + "</div>" +
        '<button class="btn primary small" id="takeOver">Взять управление</button>';
      $("#takeOver").onclick = function () { session.takenOver = false; acquire(true); };
    } else {
      b.innerHTML = icon("tv") + "<div><b>Подключение к телевизору…</b></div>";
    }
  }

  function needSession() {
    if (session.token) return true;
    toast(session.replaced ? "Сеанс открыт в другой вкладке" : "Сейчас ТВ управляет другое устройство", true);
    return false;
  }

  // вкладка в фоне больше минуты — отпускаем ТВ, чтобы не блокировать другие устройства
  var hiddenTimer = null;
  document.addEventListener("visibilitychange", function () {
    clearTimeout(hiddenTimer);
    if (document.hidden && session.token) hiddenTimer = setTimeout(function () {
      fetch("/api/session", { method: "DELETE", headers: { "X-Session": session.token } });
      session.token = null; clearInterval(session.pingTimer); renderSession();
    }, 60000);
  });

  window.addEventListener("pagehide", function () {
    // освобождаем ТВ сразу, не дожидаясь таймаута
    if (session.token) fetch("/api/session", { method: "DELETE", headers: { "X-Session": session.token }, keepalive: true });
  });

  // ---------------- API ----------------

  async function api(path, opts) {
    opts = opts || {};
    if (opts.method && opts.method !== "GET") {
      if (!needSession()) throw new Error("нет сеанса");
      opts.headers = Object.assign({ "X-Session": session.token }, opts.headers || {});
    }
    var r = await fetch("/api" + path, opts);
    if (r.status === 204) return null;
    var j = await r.json().catch(function () { return {}; });
    if (r.status === 423 || r.status === 401) { lostSession(j); throw new Error("ТВ управляет другое устройство"); }
    if (!r.ok) throw new Error(humanError(j.error, r.status));
    return j;
  }
  var ERRORS = {
    "SendToTV is not on screen: open it on the TV": "SendToTV свёрнут на телевизоре — откройте его там, и всё заработает",
    "TV storage is being moved, try again in a minute": "На ТВ переносятся файлы — попробуйте через минуту",
    "browser is not open on TV": "browser is not open on TV",
    "nothing is playing on TV": "nothing is playing on TV",
    "unsupported": "Этот тип файла не поддерживается",
    "not found": "Файл не найден — возможно, его уже удалили"
  };
  function humanError(e, status) {
    if (e && ERRORS[e]) return ERRORS[e];
    if (e && /^unsupported file type/.test(e)) return "Этот тип файла не поддерживается";
    if (status === 503) return "Телевизор занят — попробуйте через минуту";
    return e || ("ошибка " + status);
  }

  function post(path, body) {
    return api(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body || {}) });
  }

  // ---------------- навигация ----------------

  function buildNav() {
    var html = navBtn("home", "Главная", "home", "linear-gradient(135deg,#64748b,#334155)");
    CATS.forEach(function (c) { html += navBtn(c.id, c.name, c.id, "var(--c-" + c.id + ")"); });
    html += '<div class="nav-sep"></div>' + navBtn("remote", "Пульт", "remote", "linear-gradient(135deg,#0f172a,#475569)");
    $("#nav").innerHTML = html;
    document.querySelectorAll(".nav-item").forEach(function (b) { b.onclick = function () { go(b.dataset.view); }; });
  }
  function navBtn(view, label, ico, bg) {
    return '<button class="nav-item" data-view="' + view + '"><span class="nav-ico" style="background:' + bg + '">' +
      icon(ico) + '</span><span>' + label + '</span><span class="count" data-count="' + view + '"></span></button>';
  }

  function go(view) {
    state.view = view;
    if (location.hash.slice(1) !== view) history.replaceState(null, "", "#" + view);
    document.querySelectorAll(".nav-item").forEach(function (b) { b.classList.toggle("active", b.dataset.view === view); });
    var remote = view === "remote";
    $("#remote").hidden = !remote;
    $("#content").hidden = remote;
    $("#sendBox").hidden = remote || view !== "home";
    $("#clearCat").hidden = remote || view === "home";
    $("#title").textContent = view === "home" ? "Главная" : remote ? "Пульт браузера" : CAT[view].name;
    render();
    window.scrollTo(0, 0);
  }

  // ---------------- данные ----------------

  async function loadStatus() {
    try {
      var s = await api("/status");
      state.status = s;
      var label = s.visible === false ? " · В фоне" : s.screensaver ? " · Заставка" : "";
      $("#tvName").textContent = s.name + label;
      $("#mobileState").textContent = label;
      if (state.view === "remote") render();
      $("#dot").className = "dot on";
      var used = s.usedBytes || 0, free = (s.freeSpaceMb || 0) * 1024 * 1024;
      $("#storage").innerHTML = "Занято " + humanSize(used) + " из " + humanSize(used + free) +
        '<div class="bar"><i style="width:' + Math.min(100, used / Math.max(1, used + free) * 100).toFixed(1) + '%"></i></div>';
      if (typeof syncPadMode === "function") syncPadMode();
    } catch (e) {
      $("#tvName").textContent = "нет связи с телевизором";
      $("#mobileState").textContent = "";
      state.status = null;
      syncPadMode();
      $("#dot").className = "dot off";
    }
  }

  var lastSig = "";
  async function loadList() {
    try {
      var data = await api("/files");
      var sig = JSON.stringify(data.items);
      if (sig === lastSig) return;  // ничего не поменялось — не перерисовываем (не дёргаем превью)
      lastSig = sig;
      state.loaded = true;
      state.items = data.items || [];
      render();
    } catch (e) { /* статус покажет проблему */ }
  }

  // ---------------- отрисовка ----------------

  function counts() {
    var c = { home: state.items.length };
    CATS.forEach(function (x) { c[x.id] = 0; });
    state.items.forEach(function (it) { c[it.category] = (c[it.category] || 0) + 1; });
    return c;
  }

  function skeleton(n) {
    var s = "";
    for (var i = 0; i < n; i++) s += '<div class="card skeleton"><div class="thumb"></div><div class="sk-line"></div><div class="sk-line short"></div></div>';
    return '<div class="grid">' + s + "</div>";
  }

  function render() {
    if (!state.loaded && state.view !== "remote") { $("#content").innerHTML = skeleton(8); return; }
    var c = counts();
    document.querySelectorAll("[data-count]").forEach(function (el) { el.textContent = c[el.dataset.count] || ""; });
    if (state.view === "remote") { $("#subtitle").textContent = state.status && state.status.visible === false ? "Откройте SendToTV на телевизоре" : state.status && state.status.browserOpen ? "Браузер на ТВ открыт" : "Браузер на ТВ закрыт"; return; }
    var box = $("#content");
    if (state.view === "home") {
      $("#subtitle").textContent = state.items.length ? plural(state.items.length, "файл", "файла", "файлов") + " на телевизоре" : "Отправьте что-нибудь на телевизор";
      if (!state.items.length) { box.innerHTML = ""; return; }
      var html = '<h2 class="section-title">Папки</h2><div class="folders">';
      CATS.forEach(function (x) {
        html += '<button class="folder" data-go="' + x.id + '" style="background:var(--c-' + x.id + ')">' + icon(x.id) +
          "<div><b>" + x.name + "</b><small>" + plural(c[x.id] || 0, "файл", "файла", "файлов") + "</small></div></button>";
      });
      html += '</div><h2 class="section-title">Недавние</h2><div class="grid">' + state.items.slice(0, 24).map(card).join("") + "</div>";
      box.innerHTML = html;
    } else {
      var list = state.items.filter(function (it) { return it.category === state.view; });
      $("#subtitle").textContent = plural(list.length, "файл", "файла", "файлов");
      var groups = new Map();
      list.forEach(function (item) {
        var key = item.folder || "";
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(item);
      });
      var sections = "";
      groups.forEach(function (files, name) {
        if (name || groups.size > 1) sections += '<h2 class="section-title">' + esc(name || "Отдельные файлы") + "</h2>";
        sections += '<div class="grid">' + (name ? files.reverse() : files).map(card).join("") + "</div>";
      });
      box.innerHTML = list.length ? sections :
        '<div class="empty">' + icon(state.view) + "<h3>Здесь пока пусто</h3>Перетащите файлы в окно или нажмите «Отправить файлы».</div>";
    }
    box.querySelectorAll("[data-go]").forEach(function (b) { b.onclick = function () { go(b.dataset.go); }; });
    bindCards(box);
  }

  function meta(it) {
    var parts = it.folder ? [it.folder] : [];
    if (it.category === "links") parts.push(it.subtitle || it.url);
    else {
      if (it.subtitle) parts.push(it.subtitle);
      parts.push(humanSize(it.sizeBytes));
    }
    return parts.filter(Boolean).join(" • ");
  }

  function card(it) {
    var thumb = it.hasThumb ? '<img loading="lazy" src="' + it.thumbUrl + "?v=" + encodeURIComponent(it.addedAtMs || "") + (it.title ? "t" : "") + '" alt="" onerror="this.remove()">' : "";
    var badge = it.durationMs ? '<span class="badge">' + dur(it.durationMs) + "</span>" : "";
    var openLabel = it.category === "documents" ? "Читать" : it.category === "links" ? "Сайт" : "Открыть";
    var canOpenHere = it.category !== "apps";
    return '<div class="card" data-id="' + it.id + '">' +
      '<div class="thumb" style="background:var(--c-' + it.category + ')">' + icon(it.category) + thumb + badge + "</div>" +
      '<div class="card-actions">' +
        '<button data-act="show" title="Показать на телевизоре">' + icon("cast") + (it.category === "apps" ? "Установить" : "На ТВ") + "</button>" +
        (canOpenHere ? '<button class="round hide-m" data-act="open" title="' + openLabel + ' здесь">' + icon("open") + "</button>" : "") +
        (it.rawUrl ? '<button class="round hide-m" data-act="download" title="Скачать">' + icon("download") + "</button>" : "") +
        '<button class="round del" data-act="delete" title="Удалить">' + icon("delete") + "</button>" +
      "</div>" +
      '<div class="card-name" title="' + esc(it.title || it.name) + '">' + esc(it.title || it.name) + "</div>" +
      '<div class="card-meta">' + esc(meta(it)) + "</div></div>";
  }

  function bindCards(root) {
    root.querySelectorAll(".card").forEach(function (el) {
      var it = state.items.find(function (x) { return x.id === el.dataset.id; });
      if (!it) return;
      el.querySelectorAll("[data-act]").forEach(function (b) {
        b.onclick = function (e) { e.stopPropagation(); action(b.dataset.act, it); };
      });
      el.onclick = function () { action(window.matchMedia("(max-width: 860px)").matches ? "open" : "show", it); };
    });
  }

  async function action(act, it) {
    try {
      if (act === "show") {
        await post("/files/" + it.id + "/show");
        toast(it.category === "apps" ? "Подтвердите установку на телевизоре" : "Открываю на телевизоре…");
        setTimeout(pollPlayer, 900);
      } else if (act === "open") {
        if (it.category === "links") window.open(it.url, "_blank", "noopener");
        else if (it.category === "documents") window.open("/viewer.html?id=" + it.id, "_blank");
        else if (it.category === "photos") { $("#lbImg").src = it.rawUrl; $("#lightbox").hidden = false; }
        else if (it.category === "apps") action("show", it);
        else window.open(it.rawUrl, "_blank");
      } else if (act === "download") {
        location.href = it.rawUrl + "?download=1";
      } else if (act === "delete") {
        if (!confirm("Удалить «" + (it.title || it.name) + "» с телевизора?")) return;
        await api("/files/" + it.id, { method: "DELETE" });
        toast("Удалено");
        loadList(); loadStatus();
      }
    } catch (e) { toast(e.message, true); }
  }

  // ---------------- загрузка ----------------

  var folderPaths = new WeakMap();
  function sendFolder(files) {
    var media = files.filter(function (file) {
      return /\.(jpe?g|jfif|png|gif|webp|bmp|heic|heif|avif|mp4|m4v|mkv|avi|mov|webm|ts|mts|m2ts|3gp|wmv|flv|mpg|mpeg|mp3|aac|flac|ogg|oga|opus|wav|m4a|wma|mka)$/i.test(file.name);
    });
    if (files.length > media.length) toast("Пропущено немедиафайлов: " + (files.length - media.length));
    if (!media.length) { toast("Нет фото, видео или аудио", true); return; }
    media.sort(function (a,b) { return (a.webkitRelativePath || a.name).localeCompare(b.webkitRelativePath || b.name, undefined, { numeric: true }); });
    uploadFiles(media);
  }

  async function collectFolder(entry, path, result) {
    if (entry.isFile) {
      var file = await new Promise(function (ok, fail) { entry.file(ok, fail); });
      folderPaths.set(file, path);
      result.push(file);
    } else if (entry.isDirectory) {
      var reader = entry.createReader(), chunk;
      do {
        chunk = await new Promise(function (ok, fail) { reader.readEntries(ok, fail); });
        for (var i = 0; i < chunk.length; i++) await collectFolder(chunk[i], path ? path + "/" + entry.name : entry.name, result);
      } while (chunk.length);
    }
  }

  function uploadFiles(fileList) {
    var files = Array.prototype.slice.call(fileList || []);
    if (!files.length || !needSession()) return;
    var queue = files.map(function (f) {
      var q = { file: f, el: queueRow(f), cancelled: false };
      q.el.querySelector("button").onclick = function () { q.cancelled = true; q.el.remove(); };
      return q;
    });
    (async function run() {
      var ok = 0;
      for (var i = 0; i < queue.length; i++) {
        if (queue[i].cancelled) continue;
        if (!session.token) {
          queue[i].el.classList.add("err");
          queue[i].el.querySelector(".q-meta").textContent = "нет сеанса";
        } else if (await uploadOne(queue[i])) ok++;
      }
      if (ok) { toast(ok === 1 ? "Файл отправлен на телевизор" : plural(ok, "файл отправлен", "файла отправлено", "файлов отправлено")); loadList(); loadStatus(); }
      setTimeout(function () { queue.forEach(function (q) { if (q.el.classList.contains("done")) q.el.remove(); }); }, 4000);
    })();
  }

  function queueRow(f) {
    var el = document.createElement("div");
    el.className = "q";
    el.innerHTML = icon("upload") + '<span class="q-name"></span><span class="q-meta">ожидание</span><span class="q-bar"><i></i></span>' +
      '<button class="icon-btn" title="Отменить">' + icon("close") + "</button>";
    el.querySelector(".q-name").textContent = f.webkitRelativePath || (folderPaths.get(f) ? folderPaths.get(f) + "/" : "") + f.name;
    $("#queue").appendChild(el);
    if ($("#sendBox").hidden) go("home");
    return el;
  }

  function uploadOne(q) {
    return new Promise(function (resolve) {
      var f = q.file, el = q.el, xhr = new XMLHttpRequest(), started = Date.now();
      var metaEl = el.querySelector(".q-meta"), bar = el.querySelector(".q-bar i");
      // потоковая загрузка: тело = файл, имя в URL (UTF-8) — без лимитов multipart
      var folder = folderPaths.get(f) || (f.webkitRelativePath || "").split("/").slice(0, -1).join("/");
      xhr.open("POST", "/api/upload/stream?name=" + encodeURIComponent(f.name) + (folder ? "&folder=" + encodeURIComponent(folder) : ""));
      xhr.setRequestHeader("X-Session", session.token || "");
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.upload.onprogress = function (e) {
        if (!e.lengthComputable) return;
        var p = e.loaded / e.total, sec = (Date.now() - started) / 1000, speed = e.loaded / Math.max(sec, 0.1);
        bar.style.width = (p * 100).toFixed(1) + "%";
        metaEl.textContent = Math.round(p * 100) + "% • " + humanSize(speed) + "/с";
      };
      xhr.onload = function () {
        var j = {}; try { j = JSON.parse(xhr.responseText); } catch (x) { }
        if (xhr.status >= 200 && xhr.status < 300) {
          el.classList.add("done"); bar.style.width = "100%";
          metaEl.textContent = j.subtitle && j.attachedTo ? (j.attachedTo.length ? "субтитры к " + j.attachedTo[0] : "субтитры сохранены") : "готово • " + humanSize(f.size);
          resolve(true);
        } else {
          el.classList.add("err");
          if (xhr.status === 423 || xhr.status === 401) lostSession(j);
          metaEl.textContent = xhr.status === 415 ? "этот тип файла не поддерживается" : xhr.status === 413 ? "на ТВ не хватает места" :
            xhr.status === 423 ? "ТВ занят другим устройством" : (j.error || "ошибка " + xhr.status);
          resolve(false);
        }
      };
      xhr.onerror = function () { el.classList.add("err"); metaEl.textContent = "обрыв связи"; resolve(false); };
      xhr.onabort = function () { el.classList.add("err"); metaEl.textContent = "отменено"; resolve(false); };
      el.querySelector("button").onclick = function () { if (xhr.readyState && xhr.readyState < 4) xhr.abort(); else el.remove(); };
      xhr.send(f);
    });
  }

  $("#fileInput").onchange = function (e) { uploadFiles(e.target.files); e.target.value = ""; };
  $("#pickFolder").hidden = !("webkitdirectory" in $("#folderInput"));
  $("#pickFolder").onclick = function () { $("#folderInput").click(); };
  $("#folderInput").onchange = function (e) { sendFolder(Array.from(e.target.files)); e.target.value = ""; };
  $("#drop").onclick = function (e) { if (!e.target.closest("label,button")) $("#fileInput").click(); };

  // перетаскивание в любое место окна
  var dragDepth = 0;
  window.addEventListener("dragenter", function (e) { if (hasFiles(e)) { dragDepth++; document.body.classList.add("dragging"); e.preventDefault(); } });
  window.addEventListener("dragover", function (e) { if (hasFiles(e)) e.preventDefault(); });
  window.addEventListener("dragleave", function () { dragDepth = Math.max(0, dragDepth - 1); if (!dragDepth) document.body.classList.remove("dragging"); });
  window.addEventListener("drop", function (e) {
    dragDepth = 0; document.body.classList.remove("dragging");
    if (!hasFiles(e)) return;
    e.preventDefault();
    var entries = Array.from(e.dataTransfer.items || []).map(function (i) { return i.webkitGetAsEntry && i.webkitGetAsEntry(); }).filter(Boolean);
    if (!entries.some(function (entry) { return entry.isDirectory; })) { uploadFiles(e.dataTransfer.files); return; }
    var collected = [];
    Promise.all(entries.map(function (entry) { return collectFolder(entry, "", collected); }))
      .then(function () { sendFolder(collected); }).catch(function () { toast("Не удалось прочитать папку", true); });
  });
  function hasFiles(e) { return e.dataTransfer && Array.prototype.indexOf.call(e.dataTransfer.types || [], "Files") >= 0; }

  // вставка из буфера: файлы — загрузить, ссылка — в поле
  window.addEventListener("paste", function (e) {
    if (e.target && /input|textarea/i.test(e.target.tagName)) return;
    var cd = e.clipboardData; if (!cd) return;
    if (cd.files && cd.files.length) { uploadFiles(cd.files); return; }
    var t = cd.getData("text"); if (t && /^https?:\/\/|^[\w.-]+\.[a-z]{2,}/i.test(t.trim())) { go("home"); $("#linkInput").value = t.trim(); $("#linkInput").focus(); }
  });

  // ---------------- ссылки ----------------

  $("#linkForm").onsubmit = async function (e) {
    e.preventDefault();
    var url = $("#linkInput").value.trim();
    if (!url) { $("#linkInput").focus(); return; }
    try {
      await post("/links", { url: url, openNow: $("#openNow").checked });
      $("#linkInput").value = "";
      toast($("#openNow").checked ? "Открываю на телевизоре…" : "Ссылка сохранена");
      loadList();
    } catch (err) { toast(/http/.test(err.message) ? "Это не похоже на ссылку. Проверьте адрес" : err.message, true); }
  };
  $("#btnPaste").onclick = async function () {
    try { var t = await navigator.clipboard.readText(); if (t) $("#linkInput").value = t.trim(); }
    catch (e) { toast("Браузер не дал доступ к буферу. Вставьте ссылку вручную: Ctrl+V или долгое нажатие"); $("#linkInput").focus(); }
  };

  $("#clearCat").onclick = async function () {
    var c = CAT[state.view]; if (!c) return;
    if (!confirm("Удалить все файлы в разделе «" + c.name + "»?")) return;
    try { await api("/files?category=" + c.id, { method: "DELETE" }); toast("Раздел очищен"); loadList(); loadStatus(); }
    catch (e) { toast(e.message, true); }
  };

  $("#lbClose").onclick = function () { $("#lightbox").hidden = true; };
  $("#lightbox").onclick = function (e) { if (e.target.id === "lightbox") $("#lightbox").hidden = true; };
  document.addEventListener("keydown", function (e) { if (e.key === "Escape") $("#lightbox").hidden = true; });

  // ---------------- сейчас на ТВ ----------------
  // Свой вид панели под каждый тип: видео/музыка (перемотка, громкость), фото (листание,
  // слайд-шоу), документ (страницы, масштаб), браузер (назад/вперёд, переход к пульту).

  var seeking = false, playerRevision = 0, hidePlayerTimer;
  var KIND = {
    video: { name: "Видео", cat: "videos" }, audio: { name: "Музыка", cat: "audio" },
    photo: { name: "Фото", cat: "photos" }, document: { name: "Документ", cat: "documents" },
    browser: { name: "Браузер", cat: "links" }
  };
  var CONTROLS = {
    video: [["prev", "skip-back", "Предыдущий"], ["seekBy", "rew", "−10 секунд", -10000], ["toggle", "pause", "Пауза / играть", 0, "big"],
            ["seekBy", "ff", "+30 секунд", 30000], ["next", "skip-forward", "Следующий"]],
    photo: [["prev", "chevron-left", "Предыдущее фото", 0, "big2"], ["toggle", "play", "Слайд-шоу", 0, "pill"], ["next", "chevron-right", "Следующее фото", 0, "big2"]],
    document: [["prev", "chevron-up", "Предыдущая страница", 0, "big2"], ["zoomOut", "zoom-out", "Мельче"], ["zoomIn", "zoom-in", "Крупнее"],
               ["next", "chevron-down", "Следующая страница", 0, "big2"]],
    browser: [["prev", "back", "Назад"], ["next", "forward", "Вперёд"], ["reload", "refresh", "Обновить"], ["@remote", "remote", "Открыть пульт", 0, "pill"]]
  };
  CONTROLS.audio = CONTROLS.video;

  async function pollPlayer() {
    clearTimeout(state.playerTimer);
    var revision = ++playerRevision, p = null;
    try { p = await api("/player"); } catch (e) { }
    if (revision !== playerRevision) return;
    renderPlayer(p);
    state.playerTimer = setTimeout(pollPlayer, document.hidden ? 5000 : (p && p.active ? (p.kind === "photo" && p.playing ? 350 : 900) : 1800));
  }

  function renderPlayer(p) {
    var bar = $("#now");
    clearTimeout(hidePlayerTimer);
    bar.classList.remove("leaving");
    if (p && p.active && !Object.prototype.hasOwnProperty.call(KIND, p.kind)) p = null;
    if (!p || !state.lastPlayer || p.kind !== state.lastPlayer.kind || p.id !== state.lastPlayer.id) seeking = false;
    if (p && state.status && !!state.status.browserOpen !== !!(p.active && p.kind === "browser")) {
      state.status.browserOpen = p.active && p.kind === "browser";
      syncPadMode();
      if (state.view === "remote") render();
    }
    document.body.classList.toggle("has-now", !!(p && p.active));
    if (!p || !p.active) {
      if (!bar.hidden) { bar.classList.add("leaving"); hidePlayerTimer = setTimeout(function () { bar.hidden = true; bar.classList.remove("leaving"); }, 220); }
      state.lastPlayer = null; return;
    }
    bar.hidden = false;
    var k = KIND[p.kind], media = p.kind === "video" || p.kind === "audio";
    if (bar.dataset.kind !== p.kind) {
      bar.dataset.kind = p.kind;
      $("#nowControls").innerHTML = (CONTROLS[p.kind] || []).map(function (c) {
        var label = c[4] === "pill" ? "<span>" + c[2] + "</span>" : "";
        return '<button class="icon-btn ' + (c[4] || "") + '" data-cmd="' + c[0] + '" data-value="' + (c[3] || 0) + '" title="' + c[2] + '">' + icon(c[1]) + label + "</button>";
      }).join("");
      bindNowButtons($("#nowControls"));
    }
    $("#nowKind").textContent = "Сейчас на ТВ · " + k.name;
    $("#nowTitle").textContent = p.title || (p.kind === "browser" ? "Страница загружается…" : "");
    $("#nowSub").textContent = [p.folder, p.subtitle].filter(Boolean).join(" · ");
    $("#nowSeekRow").hidden = !media || !p.durationMs;
    $("#nowVolume").hidden = !(media);
    var t = bar.querySelector('[data-cmd="toggle"]');
    if (t) {
      t.hidden = p.kind === "photo" && p.count === 1;
      t.innerHTML = icon(p.kind === "photo" ? "photos" : p.playing ? "pause" : "play") + (p.kind === "photo" ? "<span>" + (p.playing ? "Пауза" : "Слайд-шоу") + "</span>" : "");
      if (p.kind === "photo") t.title = t.textContent;
      t.classList.toggle("on", !!p.playing);
    }
    bar.querySelectorAll('[data-cmd="prev"]').forEach(function (b) { b.disabled = p.hasPrev === false && p.kind !== "document"; });
    bar.querySelectorAll('[data-cmd="next"]').forEach(function (b) { b.disabled = p.hasNext === false && p.kind !== "document"; });
    if (media && !seeking && p.durationMs) {
      $("#nowSeek").value = Math.round(p.positionMs / p.durationMs * 1000);
      $("#nowSeek").style.setProperty("--p", ($("#nowSeek").value / 10) + "%");
      $("#nowPos").textContent = dur(p.positionMs);
      $("#nowDur").textContent = dur(p.durationMs);
    }
    $("#nowVol").textContent = p.muted ? "без звука" : Math.round(p.volume / Math.max(1, p.maxVolume) * 100) + "%";
    if (!state.lastPlayer || state.lastPlayer.id !== p.id || state.lastPlayer.kind !== p.kind) {
      $("#nowThumb").style.background = "var(--c-" + k.cat + ")";
      $("#nowThumb").innerHTML = p.hasThumb && p.id ? '<img src="/api/files/' + p.id + '/thumb" alt="">' : icon(k.cat === "links" ? "globe" : k.cat);
    }
    state.lastPlayer = p;
  }

  function bindNowButtons(root) {
    root.querySelectorAll("[data-cmd]").forEach(function (b) {
      b.onclick = async function () {
        if (b.dataset.cmd === "@remote") { go("remote"); return; }
        try {
          var p = await post("/player", { action: b.dataset.cmd, value: Number(b.dataset.value || 0) });
          playerRevision++;
          renderPlayer(p);
          clearTimeout(state.playerTimer);
          state.playerTimer = setTimeout(pollPlayer, 450);
          if (b.dataset.cmd === "stop") toast("Закрыто на телевизоре");
        } catch (e) { toast(e.message === "nothing is playing on TV" ? "На телевизоре уже ничего не открыто" : e.message, true); pollPlayer(); }
      };
    });
  }
  bindNowButtons($("#now"));
  $("#nowSeek").addEventListener("input", function () {
    seeking = true;
    $("#nowSeek").style.setProperty("--p", ($("#nowSeek").value / 10) + "%");
    var p = state.lastPlayer; if (p && p.durationMs) $("#nowPos").textContent = dur($("#nowSeek").value / 1000 * p.durationMs);
  });
  $("#nowSeek").addEventListener("change", async function () {
    var p = state.lastPlayer;
    if (p && p.durationMs) { try { await post("/player", { action: "seek", value: Math.round($("#nowSeek").value / 1000 * p.durationMs) }); } catch (e) { } }
    seeking = false;
  });

  // ---------------- пульт: тачпад ----------------
  // Браузер на ТВ открыт → курсор: палец — движение (с ускорением), касание — клик,
  // двойное касание с удержанием — перетаскивание, удержание — «правый клик»,
  // два пальца — прокрутка с инерцией, касание двумя пальцами — «правый клик».
  // Браузер закрыт → пульт: свайпы — стрелки, касание — OK.
  // На ПК: щелчок по тачпаду захватывает мышь (Esc — отпустить), клавиатура печатает на ТВ.

  var pad = $("#pad");
  var sens = Number(localStorage.getItem("sendtotv.sens")) || 1;
  $("#sens").value = sens;
  $("#sens").oninput = function () { sens = Number(this.value); localStorage.setItem("sendtotv.sens", sens); };
  function haptic(ms) { if (navigator.vibrate) try { navigator.vibrate(ms); } catch (e) { } }

  // Отправка: один запрос «в полёте», движения между ответами суммируются — порядок
  // сохраняется, частота сама подстраивается под сеть.
  var tx = { mx: 0, my: 0, sx: 0, sy: 0, queue: [], busy: false, rtt: 0 };
  function sendMove(dx, dy) { tx.mx += dx; tx.my += dy; pump(); }
  function sendScroll(dx, dy) { tx.sx += dx; tx.sy += dy; pump(); }
  function sendCmd(body) {
    if (!session.token || (state.status && state.status.visible === false)) return;
    if (tx.mx || tx.my) { tx.queue.push({ type: "move", dx: tx.mx, dy: tx.my }); tx.mx = tx.my = 0; }
    tx.queue.push(body); pump();
  }
  function pump() {
    if (!session.token || (state.status && state.status.visible === false)) {
      tx.queue = []; tx.mx = tx.my = tx.sx = tx.sy = 0; return;
    }
    if (tx.busy) return;
    var body = tx.queue.shift();
    if (!body && (tx.mx || tx.my)) { body = { type: "move", dx: Math.round(tx.mx * 10) / 10, dy: Math.round(tx.my * 10) / 10 }; tx.mx = tx.my = 0; }
    if (!body && (tx.sx || tx.sy)) { body = { type: "scroll", dx: Math.round(tx.sx), dy: Math.round(tx.sy) }; tx.sx = tx.sy = 0; }
    if (!body) return;
    tx.busy = true;
    var t0 = performance.now();
    post("/remote", body).then(function (r) {
      tx.rtt = tx.rtt ? tx.rtt * 0.8 + (performance.now() - t0) * 0.2 : performance.now() - t0;
      if (r && r.mode === "dpad") setPadMode("dpad");
    }).catch(function (e) {
      if (/browser/.test(e.message)) { setPadMode("dpad"); tx.queue = []; tx.mx = tx.my = tx.sx = tx.sy = 0; }
    }).then(function () { tx.busy = false; $("#padRtt").textContent = tx.rtt ? Math.round(tx.rtt) + " мс" : ""; pump(); });
  }

  var padMode = "cursor";
  function setPadMode(m) {
    if (padMode === m) return;
    padMode = m;
    pad.dataset.mode = m;
    $("#padModeLabel").textContent = m === "cursor" ? "Курсор в браузере ТВ" : "Пульт телевизора";
    // на компьютере с мышью — своя подсказка: щелчок захватывает мышь, Esc возвращает курсор
    var pc = window.matchMedia && matchMedia("(pointer: fine)").matches;
    $("#padHint").innerHTML = m === "cursor"
      ? (pc ? "Щёлкните здесь, чтобы управлять мышью и клавиатурой<br><span class=\"pad-esc\"><kbd>Esc</kbd> вернёт курсор</span>"
            : "Водите пальцем, чтобы двигать курсор<br>Касание — клик, удержание — меню<br>Двумя пальцами — прокрутка")
      : (pc ? "Щёлкните здесь: стрелки и Enter станут пультом<br><span class=\"pad-esc\"><kbd>Esc</kbd> вернёт курсор</span>"
            : "Проведите пальцем — стрелки<br>Касание — OK");
    $("#padButtons").innerHTML = m === "cursor"
      ? '<button class="btn" data-key="back">' + icon("back") + 'Назад</button><button class="btn" data-key="pageUp">' + icon("up") +
        'Выше</button><button class="btn" data-key="pageDown">' + icon("down") + 'Ниже</button><button class="btn primary" data-act="click">Клик</button>'
      : '<button class="btn" data-key="back">' + icon("back") + 'Назад</button><button class="btn primary" data-key="ok">OK</button>' +
        '<button class="btn" data-key="playpause">' + icon("play") + 'Пауза</button><button class="btn" data-act="home">' + icon("home") + 'Домой</button>';
    $("#padButtons").querySelectorAll("button").forEach(function (b) {
      b.onclick = function () {
        if (!needSession()) return;
        haptic(8);
        if (b.dataset.act === "click") sendCmd({ type: "click" });
        else if (b.dataset.act === "home") post("/player", { action: "home" }).catch(function () { });
        else sendCmd({ type: "key", key: b.dataset.key });
      };
    });
  }
  function syncPadMode() { setPadMode(state.status && state.status.browserOpen ? "cursor" : "dpad"); }

  function ripple(x, y, cls) {
    var r = pad.getBoundingClientRect(), d = document.createElement("i");
    d.className = "ripple " + (cls || ""); d.style.left = (x - r.left) + "px"; d.style.top = (y - r.top) + "px";
    pad.appendChild(d); setTimeout(function () { d.remove(); }, 500);
  }

  var P = {};  // активные касания
  var g = { start: 0, moved: 0, lastTap: 0, lastTapX: 0, lastTapY: 0, drag: false, dragArmed: false, multi: 0,
            longTimer: null, long: false, vx: 0, vy: 0, lastT: 0, inertia: 0, swipeX: 0, swipeY: 0 };

  function gain(dist, dt) {
    var v = dist / Math.max(dt, 1);            // px/мс
    return sens * (0.75 + Math.min(v, 3.5) * 0.85);  // медленно — точно, быстро — далеко
  }

  pad.addEventListener("pointerdown", function (e) {
    if (e.pointerType === "mouse") return;      // мышь — через захват указателя ниже
    if (!needSession()) return;
    try { pad.setPointerCapture(e.pointerId); } catch (x) { }
    cancelAnimationFrame(g.inertia);
    P[e.pointerId] = { x: e.clientX, y: e.clientY, t: performance.now(), sx: e.clientX, sy: e.clientY };
    var n = Object.keys(P).length;
    g.multi = Math.max(g.multi, n);
    pad.classList.add("active");
    ripple(e.clientX, e.clientY);
    if (n === 1) {
      g.start = performance.now(); g.moved = 0; g.long = false; g.multi = 1; g.swipeX = g.swipeY = 0;
      // двойное касание с удержанием = перетаскивание (как на ноутбуке)
      g.dragArmed = padMode === "cursor" && g.start - g.lastTap < 300 &&
        Math.abs(e.clientX - g.lastTapX) < 40 && Math.abs(e.clientY - g.lastTapY) < 40;
      clearTimeout(g.longTimer);
      g.longTimer = setTimeout(function () {
        if (g.moved < 10 && Object.keys(P).length === 1 && !g.drag) {
          g.long = true; haptic(25); ripple(e.clientX, e.clientY, "long");
          sendCmd(padMode === "cursor" ? { type: "longpress" } : { type: "key", key: "back" });
        }
      }, 550);
    } else clearTimeout(g.longTimer);
  });

  pad.addEventListener("pointermove", function (e) {
    var p = P[e.pointerId]; if (!p) return;
    var now = performance.now(), dx = e.clientX - p.x, dy = e.clientY - p.y, dt = now - p.t;
    p.x = e.clientX; p.y = e.clientY; p.t = now;
    var dist = Math.sqrt(dx * dx + dy * dy);
    g.moved += dist;
    var n = Object.keys(P).length;
    if (n >= 2) {
      // прокрутка двумя пальцами: шлём среднее, запоминаем скорость для инерции
      sendScroll(-dx * 2 / n, -dy * 2 / n);
      g.vx = -dx * 2 / n; g.vy = -dy * 2 / n; g.lastT = now;
      return;
    }
    if (padMode === "dpad") {
      g.swipeX += dx; g.swipeY += dy;
      var step = 55;
      if (Math.abs(g.swipeX) > step && Math.abs(g.swipeX) > Math.abs(g.swipeY)) { sendCmd({ type: "key", key: g.swipeX > 0 ? "right" : "left" }); haptic(6); g.swipeX = 0; g.swipeY = 0; }
      else if (Math.abs(g.swipeY) > step) { sendCmd({ type: "key", key: g.swipeY > 0 ? "down" : "up" }); haptic(6); g.swipeX = 0; g.swipeY = 0; }
      return;
    }
    if (g.dragArmed && !g.drag && g.moved > 6) { g.drag = true; sendCmd({ type: "down" }); haptic(12); pad.classList.add("dragging"); }
    var k = gain(dist, dt);
    sendMove(dx * k, dy * k);
  });

  function endPointer(e) {
    if (!P[e.pointerId]) return;
    delete P[e.pointerId];
    var left = Object.keys(P).length;
    if (left) return;
    clearTimeout(g.longTimer);
    pad.classList.remove("active", "dragging");
    var now = performance.now(), quick = now - g.start < 260;
    if (g.drag) { sendCmd({ type: "up" }); g.drag = false; g.dragArmed = false; return; }
    if (g.long) return;
    if (g.multi >= 2) {
      if (quick && g.moved < 14) { sendCmd(padMode === "cursor" ? { type: "longpress" } : { type: "key", key: "back" }); haptic(20); }
      else if (now - g.lastT < 60 && (Math.abs(g.vx) > 2 || Math.abs(g.vy) > 2)) inertia();
      return;
    }
    if (g.moved < 10 && quick) {
      haptic(8);
      sendCmd(padMode === "cursor" ? { type: "click" } : { type: "key", key: "ok" });
      g.lastTap = now; g.lastTapX = e.clientX; g.lastTapY = e.clientY;
    }
  }
  pad.addEventListener("pointerup", endPointer);
  pad.addEventListener("pointercancel", endPointer);

  function inertia() {
    var vx = g.vx, vy = g.vy;
    (function step() {
      vx *= 0.93; vy *= 0.93;
      if (Math.abs(vx) < 0.6 && Math.abs(vy) < 0.6) return;
      sendScroll(vx, vy);
      g.inertia = requestAnimationFrame(step);
    })();
  }

  // ----- мышь и клавиатура ПК: захват указателя -----
  pad.addEventListener("mousedown", function (e) {
    if (!needSession()) return;
    if (document.pointerLockElement !== pad && pad.requestPointerLock) { pad.requestPointerLock(); e.preventDefault(); return; }
  });
  document.addEventListener("pointerlockchange", function () {
    var locked = document.pointerLockElement === pad;
    pad.classList.toggle("locked", locked);
    $("#padLock").hidden = !locked;
    $("#padHint").hidden = locked;
  });
  document.addEventListener("mousemove", function (e) {
    if (document.pointerLockElement !== pad || padMode !== "cursor") return;
    var dist = Math.sqrt(e.movementX * e.movementX + e.movementY * e.movementY);
    var k = gain(dist, 16) * 0.8;
    sendMove(e.movementX * k, e.movementY * k);
  });
  document.addEventListener("mousedown", function (e) {
    if (document.pointerLockElement !== pad) return;
    if (padMode !== "cursor") { sendCmd({ type: "key", key: e.button === 2 ? "back" : "ok" }); return; }
    sendCmd(e.button === 2 ? { type: "longpress" } : { type: "down" });
  });
  document.addEventListener("mouseup", function (e) {
    if (document.pointerLockElement !== pad || padMode !== "cursor" || e.button === 2) return;
    sendCmd({ type: "up" });
  });
  pad.addEventListener("contextmenu", function (e) { e.preventDefault(); });
  pad.addEventListener("wheel", function (e) {
    e.preventDefault();
    if (!session.token) return;
    var m = e.deltaMode === 1 ? 30 : 1;
    if (padMode === "cursor") sendScroll(e.deltaX * m, e.deltaY * m);
  }, { passive: false });
  document.addEventListener("keydown", function (e) {
    if (document.pointerLockElement !== pad) return;
    var map = { Enter: "enter", Backspace: "backspace", Tab: "tab", ArrowUp: "up", ArrowDown: "down", ArrowLeft: "left", ArrowRight: "right" };
    if (map[e.key]) { e.preventDefault(); sendCmd({ type: "key", key: padMode === "dpad" && e.key === "Enter" ? "ok" : map[e.key] }); }
    else if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && padMode === "cursor") { e.preventDefault(); sendCmd({ type: "text", text: e.key }); }
  });

  // во весь экран (удобно держать телефон как тачпад)
  $("#padFs").onclick = function () {
    var w = $("#padWrap");
    if (document.fullscreenElement) document.exitFullscreen();
    else if (w.requestFullscreen) w.requestFullscreen().then(function () {
      if (screen.orientation && screen.orientation.lock) screen.orientation.lock("landscape").catch(function () { });
    }).catch(function () { });
  };

  // ----- ввод текста «на лету»: каждая буква сразу появляется на ТВ -----
  var live = $("#liveInput"), liveLast = "";
  live.addEventListener("input", function () {
    if (!needSession()) return;
    var v = live.value, i = 0;
    while (i < v.length && i < liveLast.length && v[i] === liveLast[i]) i++;
    for (var n = liveLast.length - i; n > 0; n--) sendCmd({ type: "key", key: "backspace" });
    if (v.length > i) sendCmd({ type: "text", text: v.slice(i) });
    liveLast = v;
  });
  live.addEventListener("keydown", function (e) {
    if (e.key === "Enter") { e.preventDefault(); sendCmd({ type: "key", key: "enter" }); live.value = ""; liveLast = ""; }
    else if (e.key === "Backspace" && !live.value) sendCmd({ type: "key", key: "backspace" });
  });
  document.querySelectorAll("#remote .remote-side [data-key]").forEach(function (b) {
    b.onclick = function () { if (needSession()) { haptic(8); sendCmd({ type: "key", key: b.dataset.key }); } };
  });
  $("#openForm").onsubmit = function (e) {
    e.preventDefault();
    var t = $("#openInput").value.trim(); if (!t) return;
    var url = /^https?:\/\//i.test(t) ? t : /^[\w.-]+\.[a-z]{2,}(\/.*)?$/i.test(t) ? "https://" + t : "https://www.google.com/search?q=" + encodeURIComponent(t);
    post("/remote", { type: "open", url: url }).then(function () {
      toast("Открываю на телевизоре…"); $("#openInput").value = ""; setTimeout(pollPlayer, 500); setTimeout(loadStatus, 1500);
    }).catch(function (err) { toast(err.message, true); });
  };
  setPadMode("dpad"); padMode = ""; syncPadMode();

  if (!navigator.clipboard || !navigator.clipboard.readText) $("#btnPaste").hidden = true;

  // ---------------- запуск ----------------

  buildNav();
  var initial = location.hash.slice(1);
  go(initial === "remote" || CAT[initial] ? initial : "home");
  acquire();
  loadStatus(); loadList(); pollPlayer();
  setInterval(function () { if (!document.hidden) { loadList(); loadStatus(); } }, 4000);
  document.addEventListener("visibilitychange", function () { if (!document.hidden) { loadList(); loadStatus(); pollPlayer(); if (!session.token && !session.replaced && !session.takenOver) acquire(); } });
})();
