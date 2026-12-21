/// Модели данных SendToTV (соответствуют docs/api.md v1.1).
library;

/// Найденный в сети телевизор (UDP-автопоиск).
class TvDevice {
  final String name;
  final String ip;
  final int httpPort;
  final String version;

  TvDevice({required this.name, required this.ip, required this.httpPort, this.version = ''});

  String get baseUrl => 'http://$ip:$httpPort';

  /// Парсинг "SENDTOTV_HERE|<имя>|<ip>|<порт>|<версия>"
  static TvDevice? parse(String msg) {
    final parts = msg.split('|');
    if (parts.length < 4 || parts[0] != 'SENDTOTV_HERE') return null;
    return TvDevice(
      name: parts[1],
      ip: parts[2],
      httpPort: int.tryParse(parts[3]) ?? 8570,
      version: parts.length > 4 ? parts[4] : '',
    );
  }
}

/// Элемент песочницы.
class TvItem {
  final String id;
  final String category; // photos | videos | audio | documents | apps | links
  final String name;
  final String? folder;
  final String? title;
  final String? subtitle;
  final int sizeBytes;
  final String? mime;
  final String? url;
  final String? rawUrl;
  final String? thumbUrl;
  final int? durationMs;

  TvItem({
    required this.id,
    required this.category,
    required this.name,
    this.folder,
    this.title,
    this.subtitle,
    this.sizeBytes = 0,
    this.mime,
    this.url,
    this.rawUrl,
    this.thumbUrl,
    this.durationMs,
  });

  factory TvItem.fromJson(Map<String, dynamic> j) => TvItem(
        id: j['id'] ?? '',
        category: j['category'] ?? '',
        name: j['name'] ?? '',
        folder: j['folder'],
        title: j['title'],
        subtitle: j['subtitle'],
        sizeBytes: (j['sizeBytes'] as num?)?.toInt() ?? 0,
        mime: j['mime'],
        url: j['url'],
        rawUrl: j['rawUrl'],
        thumbUrl: j['thumbUrl'],
        durationMs: (j['durationMs'] as num?)?.toInt(),
      );

  bool get isLink => url != null;
}

/// Статус сервера ТВ.
class TvStatus {
  final String name;
  final String version;
  final int freeSpaceMb;
  final Map<String, int> counts;
  final bool sessionBusy;
  final String? sessionHolder;

  TvStatus({
    required this.name,
    required this.version,
    required this.freeSpaceMb,
    required this.counts,
    required this.sessionBusy,
    this.sessionHolder,
  });

  factory TvStatus.fromJson(Map<String, dynamic> j) {
    final countsRaw = (j['counts'] as Map?) ?? {};
    final session = (j['session'] as Map?) ?? {};
    return TvStatus(
      name: j['name'] ?? 'ТВ',
      version: j['version'] ?? '',
      freeSpaceMb: (j['freeSpaceMb'] as num?)?.toInt() ?? 0,
      counts: countsRaw.map((k, v) => MapEntry(k.toString(), (v as num).toInt())),
      sessionBusy: session['busy'] == true,
      sessionHolder: session['holder'],
    );
  }
}

/// Что сейчас на экране ТВ (GET /api/player).
class PlayerState {
  final bool active;
  final String kind; // video | audio | photo | document
  final String title;
  final String subtitle;
  final bool playing;
  final int positionMs;
  final int durationMs;
  final bool hasNext;
  final bool hasPrev;
  final int volume;
  final int maxVolume;
  final bool muted;

  PlayerState({
    required this.active,
    this.kind = '',
    this.title = '',
    this.subtitle = '',
    this.playing = false,
    this.positionMs = 0,
    this.durationMs = 0,
    this.hasNext = false,
    this.hasPrev = false,
    this.volume = 0,
    this.maxVolume = 15,
    this.muted = false,
  });

  factory PlayerState.fromJson(Map<String, dynamic> j) => PlayerState(
        active: j['active'] == true,
        kind: j['kind'] ?? '',
        title: j['title'] ?? '',
        subtitle: j['subtitle'] ?? '',
        playing: j['playing'] == true,
        positionMs: (j['positionMs'] as num?)?.toInt() ?? 0,
        durationMs: (j['durationMs'] as num?)?.toInt() ?? 0,
        hasNext: j['hasNext'] == true,
        hasPrev: j['hasPrev'] == true,
        volume: (j['volume'] as num?)?.toInt() ?? 0,
        maxVolume: (j['maxVolume'] as num?)?.toInt() ?? 15,
        muted: j['muted'] == true,
      );

  static final inactive = PlayerState(active: false);
}

/// Ошибка API.
class ApiException implements Exception {
  final int status;
  final String message;
  ApiException(this.status, this.message);

  bool get isBusy => status == 423;
  bool get isUnauthorized => status == 401;

  @override
  String toString() => 'ApiException($status): $message';
}

/// ТВ занят другим устройством.
class TvBusyException implements Exception {
  final String holder;
  TvBusyException(this.holder);
  @override
  String toString() => 'ТВ занят: $holder';
}
