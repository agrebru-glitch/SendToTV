import 'package:flutter/material.dart';

import '../api.dart';
import '../models.dart';
import '../state.dart';

/// Экран подключения: автопоиск ТВ + ручной ввод IP + недавние адреса.
class ConnectPage extends StatefulWidget {
  final AppState state;
  const ConnectPage({super.key, required this.state});

  @override
  State<ConnectPage> createState() => _ConnectPageState();
}

class _ConnectPageState extends State<ConnectPage> {
  final _addressController = TextEditingController();
  List<TvDevice> _found = [];
  List<String> _recent = [];
  bool _searching = true;

  @override
  void initState() {
    super.initState();
    _loadRecent();
    _search();
  }

  Future<void> _loadRecent() async {
    final recent = await widget.state.recentAddresses();
    if (mounted) setState(() => _recent = recent);
  }

  Future<void> _search() async {
    setState(() => _searching = true);
    final found = await TvDiscovery.discover();
    if (mounted) {
      setState(() {
        _found = found;
        _searching = false;
      });
    }
  }

  Future<void> _connect(String address, {String? name}) async {
    final ok = await widget.state.connect(address, name: name);
    if (!ok && mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final state = widget.state;
    return Scaffold(
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 520),
          child: ListView(
            shrinkWrap: true,
            padding: const EdgeInsets.all(32),
            children: [
              const Icon(Icons.tv, size: 56),
              const SizedBox(height: 12),
              Text('SendToTV', textAlign: TextAlign.center, style: Theme.of(context).textTheme.headlineMedium),
              const SizedBox(height: 4),
              Text('Отправляйте файлы и ссылки на телевизор',
                  textAlign: TextAlign.center, style: Theme.of(context).textTheme.bodyMedium),
              const SizedBox(height: 32),

              Row(
                children: [
                  Text('Телевизоры в сети', style: Theme.of(context).textTheme.titleMedium),
                  const Spacer(),
                  if (_searching)
                    const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                  else
                    IconButton(icon: const Icon(Icons.refresh), tooltip: 'Искать снова', onPressed: _search),
                ],
              ),
              const SizedBox(height: 8),

              if (!_searching && _found.isEmpty)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 12),
                  child: Text('Не найдено. Убедитесь, что ТВ включён, приложение открыто,\n'
                      'и оба устройства в одной сети.'),
                ),
              for (final tv in _found)
                Card(
                  child: ListTile(
                    leading: const Icon(Icons.tv),
                    title: Text(tv.name),
                    subtitle: Text('${tv.ip}:${tv.httpPort}${tv.version.isNotEmpty ? ' • v${tv.version}' : ''}'),
                    trailing: state.connecting
                        ? const SizedBox(width: 20, height: 20, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.arrow_forward_ios, size: 16),
                    onTap: state.connecting ? null : () => _connect('${tv.ip}:${tv.httpPort}', name: tv.name),
                  ),
                ),

              const SizedBox(height: 24),
              Text('Ввести адрес вручную', style: Theme.of(context).textTheme.titleMedium),
              const SizedBox(height: 8),
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _addressController,
                      decoration: const InputDecoration(
                        hintText: '192.168.1.100',
                        border: OutlineInputBorder(),
                        isDense: true,
                      ),
                      onSubmitted: (v) => _connect(v),
                    ),
                  ),
                  const SizedBox(width: 8),
                  FilledButton(
                    onPressed: state.connecting ? null : () => _connect(_addressController.text),
                    child: const Text('Подключить'),
                  ),
                ],
              ),

              if (_recent.isNotEmpty) ...[
                const SizedBox(height: 16),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    for (final addr in _recent)
                      ActionChip(
                        avatar: const Icon(Icons.history, size: 16),
                        label: Text(addr),
                        onPressed: () => _connect(addr),
                      ),
                  ],
                ),
              ],

              if (state.busyHolder != null) ...[
                const SizedBox(height: 16),
                Card(
                  color: Theme.of(context).colorScheme.errorContainer,
                  child: Padding(
                    padding: const EdgeInsets.all(12),
                    child: Text('ТВ сейчас занят устройством «${state.busyHolder}».\n'
                        'Попробуйте позже или освободите ТВ на том устройстве.'),
                  ),
                ),
              ],
              if (state.error != null) ...[
                const SizedBox(height: 16),
                Card(
                  color: Theme.of(context).colorScheme.errorContainer,
                  child: Padding(
                    padding: const EdgeInsets.all(12),
                    child: Text(state.error!),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  @override
  void dispose() {
    _addressController.dispose();
    super.dispose();
  }
}
