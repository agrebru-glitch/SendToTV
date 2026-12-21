import 'package:flutter/material.dart';

import 'state.dart';
import 'ui/connect_page.dart';
import 'ui/home_page.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(SendToTvApp());
}

class SendToTvApp extends StatelessWidget {
  SendToTvApp({super.key});

  final AppState state = AppState();

  @override
  Widget build(BuildContext context) {
    const seed = Color(0xFF4F8CFF);
    return MaterialApp(
      title: 'SendToTV',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: seed, brightness: Brightness.light, useMaterial3: true),
      darkTheme: ThemeData(colorSchemeSeed: seed, brightness: Brightness.dark, useMaterial3: true),
      home: AnimatedBuilder(
        animation: state,
        builder: (context, _) =>
            state.connected ? HomePage(state: state) : ConnectPage(state: state),
      ),
    );
  }
}
