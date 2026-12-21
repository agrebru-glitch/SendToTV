import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models.dart';
import '../state.dart';

class _UploadJob {
  final String name;
  double progress = 0;
  String status = 'В очереди'; // В очереди | Загрузка | Готово | Ошибка
  final String? folder;
  _UploadJob(this.name, {this.folder});
}

/// Вкладка «Отправить»: файлы и ссылки.
class SendPanel extends StatefulWidget {
  final AppState state;
  const SendPanel({super.key, required this.state});

  @override
  State<SendPanel> createState() => _SendPanelState();
}

class _SendPanelState extends State<SendPanel> {
  final _linkController = TextEditingController();
  final List<_UploadJob> _jobs = [];
  bool _uploading = false;
  bool _linkSending = false;

  Future<void> _pickAndSend() async {
    final result = await FilePicker.platform.pickFiles(allowMultiple: true);
    if (result == null || result.files.isEmpty) return;
    if (!mounted || _uploading) return;
    final files = result.files.where((f) => f.path != null).toList();
    _jobs.addAll(files.map((f) => _UploadJob(f.name)));
    await _processQueue(files.map((f) => f.path!).toList());
  }

  Future<void> _pickFolder() async {
    final path = await FilePicker.platform.getDirectoryPath();
    if (path == null || !mounted || _uploading) return;
    final dir = Directory(path);
    final media = RegExp(r'\.(jpe?g|jfif|png|gif|webp|bmp|heic|heif|avif|mp4|m4v|mkv|avi|mov|webm|ts|mts|m2ts|3gp|wmv|flv|mpg|mpeg|mp3|aac|flac|ogg|oga|opus|wav|m4a|wma|mka)$', caseSensitive: false);
    try {
      final entries = await dir.list(recursive: true, followLinks: false)
          .where((f) => f is File && media.hasMatch(f.path)).toList();
      if (!mounted || _uploading) return;
      if (entries.isEmpty) { _snack('Нет фото, видео или аудио'); return; }
      entries.sort((a, b) => a.path.compareTo(b.path));
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Отправить папку?'),
          content: Text('Медиафайлов, включая вложенные папки: ' + entries.length.toString()),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Отмена')),
            FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Отправить')),
          ],
        ),
      );
      if (!mounted || confirmed != true || _uploading) return;
      for (final entry in entries) {
        final parts = entry.path.substring(dir.parent.path.length).split(Platform.pathSeparator).where((p) => p.isNotEmpty).toList();
        final name = parts.removeLast();
        _jobs.add(_UploadJob(name, folder: parts.join('/')));
      }
      await _processQueue(entries.map((f) => f.path).toList());
    } on FileSystemException {
      _snack('Нет доступа к папке');
    }
  }

  Future<void> _processQueue(List<String> paths) async {
    if (_uploading) return;
    _uploading = true;
    var jobIndex = _jobs.length - paths.length;
    for (final path in paths) {
      if (!mounted) break;
      final job = _jobs[jobIndex++];
      job.status = 'Загрузка';
      setState(() {});
      try {
        await widget.state.client.uploadFile(
          File(path),
          job.name,
          folder: job.folder,
          onProgress: (p) {
            job.progress = p;
            if (mounted) setState(() {});
          },
        );
        job.status = 'Готово';
        job.progress = 1;
      } on TvBusyException catch (e) {
        job.status = 'ТВ занят: ${e.holder}';
      } catch (e) {
        job.status = 'Ошибка: $e';
      }
      if (mounted) setState(() {});
    }
    if (!mounted) return;
    setState(() => _uploading = false);
    widget.state.refreshStatus();
  }

  Future<void> _sendLink({bool openNow = false}) async {
    final url = _linkController.text.trim();
    if (!url.startsWith('http://') && !url.startsWith('https://')) {
      _snack('Ссылка должна начинаться с http:// или https://');
      return;
    }
    setState(() => _linkSending = true);
    try {
      await widget.state.client.sendLink(url, openNow: openNow);
      _linkController.clear();
      _snack(openNow ? 'Открываю на ТВ…' : 'Ссылка отправлена');
    } on TvBusyException catch (e) {
      _snack('ТВ занят: ${e.holder}');
    } catch (e) {
      _snack('Ошибка: $e');
    } finally {
      if (mounted) setState(() => _linkSending = false);
    }
  }

  Future<void> _pasteFromClipboard() async {
    final data = await Clipboard.getData('text/plain');
    final text = data?.text?.trim();
    if (text != null && text.isNotEmpty) {
      _linkController.text = text;
    } else {
      _snack('Буфер обмена пуст');
    }
  }

  void _snack(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.all(24),
      children: [
        Text('Отправить файл', style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 8),
        Text('Фото, видео, аудио, документы и APK попадут в песочницу ТВ по категориям.',
            style: Theme.of(context).textTheme.bodyMedium),
        const SizedBox(height: 12),
        FilledButton.icon(
          icon: const Icon(Icons.upload_file),
          label: const Text('Выбрать файлы…'),
          onPressed: _uploading ? null : _pickAndSend,
        ),
        OutlinedButton.icon(
          icon: const Icon(Icons.folder_open),
          label: const Text('Отправить папку с медиа'),
          onPressed: _uploading ? null : _pickFolder,
        ),
        if (_jobs.isNotEmpty) ...[
          const SizedBox(height: 16),
          for (final job in _jobs.reversed)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 4),
              child: Row(
                children: [
                  Expanded(
                    flex: 3,
                    child: Text(job.name, overflow: TextOverflow.ellipsis),
                  ),
                  Expanded(
                    flex: 2,
                    child: LinearProgressIndicator(value: job.status == 'Загрузка' ? job.progress : null),
                  ),
                  const SizedBox(width: 12),
                  SizedBox(
                    width: 170,
                    child: Text(
                      job.status == 'Загрузка'
                          ? '${(job.progress * 100).toStringAsFixed(0)}%'
                          : job.status,
                      style: Theme.of(context).textTheme.bodySmall,
                    ),
                  ),
                ],
              ),
            ),
        ],
        const SizedBox(height: 32),
        const Divider(),
        const SizedBox(height: 16),
        Text('Отправить ссылку', style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(
              child: TextField(
                controller: _linkController,
                decoration: const InputDecoration(
                  hintText: 'https://…',
                  border: OutlineInputBorder(),
                  isDense: true,
                ),
                onSubmitted: (_) => _sendLink(),
              ),
            ),
            const SizedBox(width: 8),
            IconButton(
              icon: const Icon(Icons.content_paste),
              tooltip: 'Взять из буфера обмена',
              onPressed: _pasteFromClipboard,
            ),
          ],
        ),
        const SizedBox(height: 12),
        Row(
          children: [
            FilledButton.icon(
              icon: const Icon(Icons.send),
              label: const Text('Отправить ссылку'),
              onPressed: _linkSending ? null : () => _sendLink(),
            ),
            const SizedBox(width: 8),
            OutlinedButton.icon(
              icon: const Icon(Icons.open_in_new),
              label: const Text('Сразу открыть на ТВ'),
              onPressed: _linkSending ? null : () => _sendLink(openNow: true),
            ),
          ],
        ),
      ],
    );
  }

  @override
  void dispose() {
    _linkController.dispose();
    super.dispose();
  }
}
