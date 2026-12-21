/// Состояние приложения: подключение к ТВ, сеанс, статус.
library;

import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'api.dart';
import 'models.dart';

class AppState extends ChangeNotifier {
  TvClient? _client;
  TvDevice? device;
  TvStatus? status;
  bool connecting = false;
  String? error;
  String? busyHolder;

  bool get connected => _client != null && _client!.hasSession;
  TvClient get client => _client!;

  Future<String> _clientId() async {
    final prefs = await SharedPreferences.getInstance();
    var id = prefs.getString('clientId');
    if (id == null) {
      id = 'mac-${DateTime.now().millisecondsSinceEpoch}-${identityHashCode(this)}';
      await prefs.setString('clientId', id);
    }
    return id;
  }

  Future<List<String>> recentAddresses() async {
    final prefs = await SharedPreferences.getInstance();
    return prefs.getStringList('recentTvs') ?? [];
  }

  Future<void> _remember(String address) async {
    final prefs = await SharedPreferences.getInstance();
    final list = prefs.getStringList('recentTvs') ?? [];
    list.remove(address);
    list.insert(0, address);
    await prefs.setStringList('recentTvs', list.take(5).toList());
  }

  /// Подключение к ТВ: адрес вида "192.168.1.5" или "192.168.1.5:8570".
  Future<bool> connect(String address, {String? name}) async {
    connecting = true;
    error = null;
    busyHolder = null;
    notifyListeners();
    try {
      var base = address.trim();
      if (!base.startsWith('http')) base = 'http://$base';
      if (!base.contains(':', 7)) base = '$base:8570';

      final client = TvClient(base, clientId: await _clientId());
      final st = await client.getStatus();
      await client.acquireSession(_deviceName());

      client.onSessionLost = () {
        error = 'Сеанс потерян — ТВ перехватило другое устройство';
        disconnect(notifyOnly: true);
      };

      _client = client;
      device = TvDevice(name: name ?? st.name, ip: Uri.parse(base).host, httpPort: Uri.parse(base).port);
      status = st;
      await _remember(address.trim());
      return true;
    } on TvBusyException catch (e) {
      busyHolder = e.holder;
      return false;
    } catch (e) {
      error = 'Не удалось подключиться: $e';
      return false;
    } finally {
      connecting = false;
      notifyListeners();
    }
  }

  String _deviceName() {
    try {
      return '${Platform.localHostname} (macOS)';
    } catch (_) {
      return 'Mac';
    }
  }

  Future<void> refreshStatus() async {
    if (_client == null) return;
    try {
      status = await _client!.getStatus();
      notifyListeners();
    } catch (_) {}
  }

  Future<void> disconnect({bool notifyOnly = false}) async {
    if (!notifyOnly) await _client?.releaseSession();
    _client?.dispose();
    _client = null;
    device = null;
    status = null;
    notifyListeners();
  }
}
