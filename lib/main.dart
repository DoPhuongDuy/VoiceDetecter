import 'package:material_ui/material_ui.dart';

import 'voice_page.dart';

void main() {
  runApp(const VoiceApp());
}

class VoiceApp extends StatelessWidget {
  const VoiceApp({super.key});

  static ThemeData _theme(Brightness brightness) => ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF00696E),
          brightness: brightness,
        ),
      );

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Tách giọng',
      theme: _theme(Brightness.light),
      darkTheme: _theme(Brightness.dark),
      home: const VoicePage(),
    );
  }
}
