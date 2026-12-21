import 'dart:async';

import 'package:flutter/material.dart';

import '../models.dart';
import '../state.dart';

/// Нижняя панель «Сейчас на ТВ»: управление воспроизведением.
class PlayerBar extends StatefulWidget {
  final AppState state;
  const PlayerBar({super.key, required this.state});

  @override
  State<PlayerBar> createState() => _PlayerBarState();
}

class _PlayerBarState extends State<PlayerBar> {
  PlayerState _player = PlayerState.inactive;
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _poll();
    _timer = Timer.periodic(const Duration(seconds: 2), (_) => _poll());
  }

  Future<void> _poll() async {
    if (!widget.state.connected) return;
    final p = await widget.state.client.getPlayer();
    if (mounted) setState(() => _player = p);
  }

  Future<void> _action(String action, {int? value}) async {
    try {
      await widget.state.client.playerAction(action, value: value);
      _poll();
    } catch (_) {}
  }

  String _fmt(int ms) {
    final s = ms ~/ 1000;
    final m = s ~/ 60;
    final h = m ~/ 60;
    final mm = (m % 60).toString().padLeft(2, '0');
    final ss = (s % 60).toString().padLeft(2, '0');
    return h > 0 ? '$h:$mm:$ss' : '$mm:$ss';
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!_player.active) return const SizedBox.shrink();

    final media = _player.kind == 'audio' || _player.kind == 'video';
    final doc = _player.kind == 'document';
    final browser = _player.kind == 'browser';
    final photo = _player.kind == 'photo';
    if (!media && !doc && !browser && !photo) return const SizedBox.shrink();
    final hasSeek = media && _player.durationMs > 0;
    return Material(
      elevation: 8,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Icon(browser ? Icons.language : _player.kind == 'audio'
                    ? Icons.music_note
                    : _player.kind == 'photo'
                        ? Icons.photo
                        : _player.kind == 'document'
                            ? Icons.description
                            : Icons.movie),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    _player.subtitle.isNotEmpty ? '${_player.title} — ${_player.subtitle}' : _player.title,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                if (media) IconButton(
                  icon: Icon(_player.muted ? Icons.volume_off : Icons.volume_up),
                  onPressed: () => _action('mute'),
                ),
                if (media) SizedBox(
                  width: 120,
                  child: Slider(
                    value: _player.maxVolume > 0 ? _player.volume / _player.maxVolume : 0,
                    onChanged: (v) => _action('volume', value: (v * _player.maxVolume).round()),
                  ),
                ),
              ],
            ),
            Wrap(
              alignment: WrapAlignment.center,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                IconButton(
                  icon: Icon(media ? Icons.skip_previous : Icons.chevron_left),
                  tooltip: photo ? 'Предыдущее фото' : 'Назад',
                  onPressed: doc || _player.hasPrev ? () => _action('prev') : null,
                ),
                if (media) IconButton(
                  iconSize: 36,
                  icon: Icon(_player.playing ? Icons.pause_circle : Icons.play_circle),
                  onPressed: () => _action('toggle'),
                ),
                if (photo && (_player.hasPrev || _player.hasNext))
                  TextButton.icon(icon: const Icon(Icons.slideshow),
                    label: Text(_player.playing ? 'Пауза' : 'Слайд-шоу'),
                    onPressed: () => _action('toggle')),
                if (browser) IconButton(icon: const Icon(Icons.refresh), onPressed: () => _action('reload')),
                if (doc) IconButton(icon: const Icon(Icons.zoom_out), onPressed: () => _action('zoomOut')),
                if (doc) IconButton(icon: const Icon(Icons.zoom_in), onPressed: () => _action('zoomIn')),
                IconButton(
                  icon: Icon(media ? Icons.skip_next : Icons.chevron_right),
                  tooltip: photo ? 'Следующее фото' : 'Вперёд',
                  onPressed: doc || _player.hasNext ? () => _action('next') : null,
                ),
                IconButton(icon: const Icon(Icons.close), tooltip: 'Закрыть на ТВ', onPressed: () => _action('stop')),
              ],
            ),
            if (hasSeek) Row(
              children: [
                  Text(_fmt(_player.positionMs), style: Theme.of(context).textTheme.bodySmall),
                  Expanded(
                    child: Slider(
                      value: (_player.positionMs / _player.durationMs).clamp(0.0, 1.0).toDouble(),
                      onChangeEnd: (v) => _action('seek', value: (v * _player.durationMs).round()),
                      onChanged: (_) {},
                    ),
                  ),
                  Text(_fmt(_player.durationMs), style: Theme.of(context).textTheme.bodySmall),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
