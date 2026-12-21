/// Клиент HTTP API и UDP-автопоиска SendToTV (docs/api.md v1.1).
///
/// Только dart:io и dart:convert — без внешних HTTP-пакетов.
library;

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'models.dart';

/// UDP-автопоиск ТВ в локальной сети (порт 8571).
class TvDiscovery {
  /// Ищет телевизоры [timeout] времени. Делает две попытки с паузой.
  static Future<List<TvDevice>> discover({Duration timeout = const Duration(seconds: 2)}) async {
    final found = <String, TvDevice>{};
    for (var attempt = 0; attempt < 2; attempt++) {
      final socket = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
      socket.broadcastEnabled = true;
      final timer = Timer(timeout, () => socket.close());
      final sub = socket.listen((event) {
        if (event == RawSocketEvent.read) {
          final dg = socket.receive();
          if (dg == null) return;
          final msg = utf8.decode(dg.data, allowMalformed: true).trim();
          final dev = TvDevice.parse(msg);
          if (dev != null) found[dev.ip] = dev;
        }
      });
      socket.send(
        utf8.encode('SENDTOTV_DISCOVER'),
        InternetAddress('255.255.255.255'),
        8571,
      );
      await sub.asFuture<void>().catchError((_) {});
      timer.cancel();
      socket.close();
      if (found.isNotEmpty) break;
    }
    return found.values.toList();
  }
}

/// HTTP-клиент одного телевизора с поддержкой сеанса (X-Session).
class TvClient {
  final String baseUrl;
  final String clientId;
  final HttpClient _http = HttpClient();

  String? _sessionToken;
  Timer? _pingTimer;
  void Function()? onSessionLost;

  TvClient(this.baseUrl, {required this.clientId});

  bool get hasSession => _sessionToken != null;

  void dispose() {
    _pingTimer?.cancel();
    _http.close(force: true);
  }

  // ---------- сеанс ----------

  /// Захватывает сеанс. Бросает [TvBusyException], если ТВ занят.
  Future<void> acquireSession(String clientName) async {
    final resp = await _request('POST', '/api/session',
        body: {'clientId': clientId, 'name': clientName}, withSession: false);
    final token = resp['token'] as String?;
    if (token == null) throw ApiException(500, 'Сервер не выдал токен сеанса');
    _sessionToken = token;
    _startPing();
  }

  Future<void> releaseSession() async {
    _pingTimer?.cancel();
    if (_sessionToken != null) {
      try {
        await _request('DELETE', '/api/session');
      } catch (_) {}
      _sessionToken = null;
    }
  }

  void _startPing() {
    _pingTimer?.cancel();
    _pingTimer = Timer.periodic(const Duration(seconds: 5), (_) async {
      try {
        await _request('GET', '/api/session', extraHeaders: {'X-Client': clientId});
      } catch (_) {
        _sessionToken = null;
        onSessionLost?.call();
      }
    });
  }

  // ---------- запросы ----------

  Future<TvStatus> getStatus() async =>
      TvStatus.fromJson(await _request('GET', '/api/status', withSession: false));

  Future<List<TvItem>> getFiles({String? category}) async {
    final j = await _request('GET', '/api/files',
        query: category == null || category.isEmpty ? null : {'category': category},
        withSession: false);
    final items = (j['items'] as List?) ?? [];
    return items.map((e) => TvItem.fromJson(Map<String, dynamic>.from(e))).toList();
  }

  Future<void> deleteFile(String id) => _request('DELETE', '/api/files/$id');

  Future<void> clearCategory(String category) =>
      _request('DELETE', '/api/files', query: {'category': category});

  Future<void> showOnTv(String id, {String? player}) =>
      _request('POST', '/api/files/$id/show', body: player == null ? {} : {'player': player});

  Future<void> sendLink(String url, {String? name, bool openNow = false}) =>
      _request('POST', '/api/links',
          body: {'url': url, if (name != null && name.isNotEmpty) 'name': name, 'openNow': openNow});

  Future<PlayerState> getPlayer() async {
    try {
      return PlayerState.fromJson(await _request('GET', '/api/player', withSession: false));
    } catch (_) {
      return PlayerState.inactive;
    }
  }

  Future<void> playerAction(String action, {int? value}) =>
      _request('POST', '/api/player', body: {'action': action, if (value != null) 'value': value});

  Future<void> remoteKey(String key) => _request('POST', '/api/remote', body: {'type': 'key', 'key': key});

  Future<void> remoteOpen(String url) => _request('POST', '/api/remote', body: {'type': 'open', 'url': url});

  /// Потоковая загрузка файла на ТВ (POST /api/upload/stream).
  /// [onProgress] — от 0.0 до 1.0.
  Future<void> uploadFile(
    File file,
    String name, {
    String? category,
    String? folder,
    void Function(double progress)? onProgress,
  }) async {
    final length = await file.length();
    final uri = _uri('/api/upload/stream', {
      'name': name,
      if (folder != null && folder.isNotEmpty) 'folder': folder,
      if (category != null && category.isNotEmpty) 'category': category,
    });
    final request = await _http.postUrl(uri);
    _applySession(request.headers);
    request.headers.contentType = ContentType.binary;
    request.contentLength = length;

    var sent = 0;
    await request.addStream(file.openRead().map((chunk) {
      sent += chunk.length;
      if (length > 0) onProgress?.call(sent / length);
      return chunk;
    }));

    final response = await request.close();
    final body = await utf8.decoder.bind(response).join();
    _throwIfError(response.statusCode, body);
  }

  // ---------- внутреннее ----------

  Uri _uri(String path, [Map<String, String>? query]) =>
      Uri.parse('$baseUrl$path').replace(queryParameters: query);

  void _applySession(HttpHeaders headers) {
    if (_sessionToken != null) headers.set('X-Session', _sessionToken!);
  }

  Future<Map<String, dynamic>> _request(
    String method,
    String path, {
    Map<String, dynamic>? body,
    Map<String, String>? query,
    Map<String, String>? extraHeaders,
    bool withSession = true,
  }) async {
    final uri = _uri(path, query);
    final request = await _http.openUrl(method, uri);
    if (withSession) _applySession(request.headers);
    extraHeaders?.forEach((k, v) => request.headers.set(k, v));
    if (body != null) {
      request.headers.contentType = ContentType.json;
      request.write(jsonEncode(body));
    }
    final response = await request.close();
    final text = await utf8.decoder.bind(response).join();
    _throwIfError(response.statusCode, text);
    if (text.isEmpty) return {};
    final decoded = jsonDecode(text);
    return decoded is Map<String, dynamic> ? decoded : {};
  }

  void _throwIfError(int status, String body) {
    if (status >= 200 && status < 300) return;
    String message = 'HTTP $status';
    String? holder;
    try {
      final j = jsonDecode(body);
      if (j is Map) {
        message = j['error']?.toString() ?? message;
        holder = j['holder']?.toString();
      }
    } catch (_) {}
    if (status == 423) throw TvBusyException(holder ?? 'другое устройство');
    throw ApiException(status, message);
  }
}
