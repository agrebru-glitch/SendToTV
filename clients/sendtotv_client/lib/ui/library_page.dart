import 'package:flutter/material.dart';

import '../models.dart';
import '../state.dart';

/// Вкладка «Библиотека»: содержимое песочницы ТВ по категориям.
class LibraryPage extends StatefulWidget {
  final AppState state;
  const LibraryPage({super.key, required this.state});

  @override
  State<LibraryPage> createState() => _LibraryPageState();
}

class _LibraryPageState extends State<LibraryPage> {
  static const _categories = <String, String>{
    '': 'Все',
    'photos': 'Фото',
    'videos': 'Видео',
    'audio': 'Аудио',
    'documents': 'Документы',
    'apps': 'Приложения',
    'links': 'Ссылки',
  };
  static const _catNames = <String, String>{
    'photos': 'Фото',
    'videos': 'Видео',
    'audio': 'Аудио',
    'documents': 'Документ',
    'apps': 'APK',
    'links': 'Ссылка',
  };

  String _category = '';
  List<TvItem>? _items;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final items = await widget.state.client.getFiles(category: _category);
      if (mounted) {
        setState(() {
          _items = items;
          _error = null;
        });
      }
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    }
  }

  Future<void> _show(TvItem item) async {
    try {
      await widget.state.client.showOnTv(item.id);
    } catch (e) {
      _snack('Ошибка: $e');
    }
  }

  Future<void> _delete(TvItem item) async {
    final confirm = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Удалить?'),
        content: Text(item.name),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Отмена')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('Удалить')),
        ],
      ),
    );
    if (confirm != true) return;
    try {
      await widget.state.client.deleteFile(item.id);
      _load();
      widget.state.refreshStatus();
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
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 16, 16, 8),
          child: Wrap(
            spacing: 8,
            children: [
              for (final entry in _categories.entries)
                ChoiceChip(
                  label: Text(entry.value),
                  selected: _category == entry.key,
                  onSelected: (_) {
                    setState(() {
                      _category = entry.key;
                      _items = null;
                    });
                    _load();
                  },
                ),
              IconButton(icon: const Icon(Icons.refresh), tooltip: 'Обновить', onPressed: _load),
            ],
          ),
        ),
        Expanded(
          child: _error != null
              ? Center(child: Text('Ошибка загрузки: $_error'))
              : _items == null
                  ? const Center(child: CircularProgressIndicator())
                  : _items!.isEmpty
                      ? const Center(child: Text('Песочница пуста'))
                      : GridView.builder(
                          padding: const EdgeInsets.all(16),
                          gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
                            maxCrossAxisExtent: 220,
                            mainAxisSpacing: 12,
                            crossAxisSpacing: 12,
                            childAspectRatio: 0.85,
                          ),
                          itemCount: _items!.length,
                          itemBuilder: (context, i) => _ItemCard(
                            item: _items![i],
                            baseUrl: widget.state.client.baseUrl,
                            onShow: () => _show(_items![i]),
                            onDelete: () => _delete(_items![i]),
                          ),
                        ),
        ),
      ],
    );
  }
}

class _ItemCard extends StatelessWidget {
  final TvItem item;
  final String baseUrl;
  final VoidCallback onShow;
  final VoidCallback onDelete;

  const _ItemCard({required this.item, required this.baseUrl, required this.onShow, required this.onDelete});

  IconData get _icon => switch (item.category) {
        'photos' => Icons.photo,
        'videos' => Icons.movie,
        'audio' => Icons.music_note,
        'documents' => Icons.description,
        'apps' => Icons.android,
        'links' => Icons.link,
        _ => Icons.insert_drive_file,
      };

  @override
  Widget build(BuildContext context) {
    final thumb = item.thumbUrl;
    return Card(
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onShow,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Expanded(
              child: thumb != null
                  ? Image.network(
                      '$baseUrl$thumb',
                      fit: BoxFit.cover,
                      errorBuilder: (_, __, ___) => Icon(_icon, size: 48),
                    )
                  : Center(child: Icon(_icon, size: 48)),
            ),
            Padding(
              padding: const EdgeInsets.all(8),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(item.title ?? item.name, maxLines: 2, overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.bodyMedium),
                  const SizedBox(height: 2),
                  Text(
                    item.folder ?? _LibraryPageState._catNames[item.category] ?? item.category,
                    maxLines: 1, overflow: TextOverflow.ellipsis,
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ],
              ),
            ),
            Row(
              children: [
                const SizedBox(width: 4),
                Expanded(
                  child: TextButton.icon(
                    icon: Icon(item.category == 'apps' ? Icons.install_mobile : Icons.cast, size: 18),
                    label: Text(item.category == 'apps' ? 'Установить' : 'На ТВ'),
                    onPressed: onShow,
                  ),
                ),
                IconButton(
                  icon: const Icon(Icons.delete_outline, size: 18),
                  tooltip: 'Удалить',
                  onPressed: onDelete,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
