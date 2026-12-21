import 'package:flutter/material.dart';

import '../state.dart';

/// Вкладка «Пульт»: управление браузером ТВ (базовые команды).
class RemotePage extends StatefulWidget {
  final AppState state;
  const RemotePage({super.key, required this.state});

  @override
  State<RemotePage> createState() => _RemotePageState();
}

class _RemotePageState extends State<RemotePage> {
  final _urlController = TextEditingController();

  Future<void> _run(Future<void> Function() action, [String? okMsg]) async {
    try {
      await action();
      if (okMsg != null) _snack(okMsg);
    } catch (e) {
      _snack('Ошибка: $e');
    }
  }

  void _snack(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  @override
  Widget build(BuildContext context) {
    final client = widget.state.client;
    final keyButtons = <(IconData, String, String)>[
      (Icons.arrow_back, 'back', 'Назад'),
      (Icons.arrow_forward, 'forward', 'Вперёд'),
      (Icons.refresh, 'reload', 'Обновить'),
      (Icons.arrow_upward, 'up', 'Вверх'),
      (Icons.arrow_downward, 'down', 'Вниз'),
      (Icons.keyboard_return, 'enter', 'Enter'),
      (Icons.zoom_in, 'zoomIn', 'Масштаб +'),
      (Icons.zoom_out, 'zoomOut', 'Масштаб −'),
      (Icons.close, 'close', 'Закрыть'),
    ];

    return ListView(
      padding: const EdgeInsets.all(24),
      children: [
        Text('Открыть страницу на ТВ', style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(
              child: TextField(
                controller: _urlController,
                decoration: const InputDecoration(
                  hintText: 'https://…',
                  border: OutlineInputBorder(),
                  isDense: true,
                ),
                onSubmitted: (v) => _run(() => client.remoteOpen(v.trim()), 'Открываю…'),
              ),
            ),
            const SizedBox(width: 8),
            FilledButton(
              onPressed: () => _run(() => client.remoteOpen(_urlController.text.trim()), 'Открываю…'),
              child: const Text('Открыть'),
            ),
          ],
        ),
        const SizedBox(height: 32),
        Text('Управление браузером ТВ', style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        Wrap(
          spacing: 12,
          runSpacing: 12,
          children: [
            for (final (icon, key, label) in keyButtons)
              ElevatedButton.icon(
                icon: Icon(icon, size: 18),
                label: Text(label),
                onPressed: () => _run(() => client.remoteKey(key)),
              ),
          ],
        ),
        const SizedBox(height: 16),
        Text(
          'Полный тачпад-курсор есть в веб-клиенте ТВ (http://<ip>:8570, раздел «Пульт»).',
          style: Theme.of(context).textTheme.bodySmall,
        ),
      ],
    );
  }

  @override
  void dispose() {
    _urlController.dispose();
    super.dispose();
  }
}
