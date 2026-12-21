import 'dart:async';

import 'package:flutter/material.dart';

import '../models.dart';
import '../state.dart';
import 'library_page.dart';
import 'player_bar.dart';
import 'remote_page.dart';
import 'send_panel.dart';

/// Главный экран: боковая навигация + панель плеера снизу.
class HomePage extends StatefulWidget {
  final AppState state;
  const HomePage({super.key, required this.state});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  int _tab = 0;
  Timer? _statusTimer;

  @override
  void initState() {
    super.initState();
    _statusTimer = Timer.periodic(const Duration(seconds: 10), (_) => widget.state.refreshStatus());
  }

  @override
  void dispose() {
    _statusTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final state = widget.state;
    final pages = [
      SendPanel(state: state),
      LibraryPage(state: state),
      RemotePage(state: state),
    ];

    return Scaffold(
      body: Column(
        children: [
          Expanded(
            child: Row(
              children: [
                NavigationRail(
                  selectedIndex: _tab,
                  onDestinationSelected: (i) => setState(() => _tab = i),
                  labelType: NavigationRailLabelType.all,
                  leading: const Padding(
                    padding: EdgeInsets.symmetric(vertical: 12),
                    child: Icon(Icons.tv, size: 32),
                  ),
                  destinations: const [
                    NavigationRailDestination(icon: Icon(Icons.send), label: Text('Отправить')),
                    NavigationRailDestination(icon: Icon(Icons.photo_library), label: Text('Библиотека')),
                    NavigationRailDestination(icon: Icon(Icons.settings_remote), label: Text('Пульт')),
                  ],
                ),
                const VerticalDivider(width: 1),
                Expanded(child: IndexedStack(index: _tab, children: pages)),
              ],
            ),
          ),
          PlayerBar(state: state),
        ],
      ),
      appBar: AppBar(
        title: Text(state.device?.name ?? 'SendToTV'),
        actions: [
          if (state.status != null)
            Center(
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 12),
                child: Text(
                  'свободно ${state.status!.freeSpaceMb} МБ',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
              ),
            ),
          TextButton.icon(
            icon: const Icon(Icons.link_off),
            label: const Text('Отключиться'),
            onPressed: () => state.disconnect(),
          ),
          const SizedBox(width: 8),
        ],
      ),
    );
  }
}
