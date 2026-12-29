import 'package:material_ui/material_ui.dart';

import 'conversation/conversation.dart';
import 'conversation/conversation_page.dart';
import 'learning/learning.dart';
import 'learning/learning_page.dart';
import 'monitoring/system_stats.dart';
import 'separation/voice_engine.dart';
import 'separation/voice_page.dart';
import 'settings/app_settings.dart';
import 'settings/settings_page.dart';
import 'storage/files_page.dart';

/// Bốn tab: tách giọng, trò chuyện, kho lưu trữ và kho học tập.
/// Tất cả luôn sống để giữ trạng thái khi đổi tab.
class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  // Dùng chung giữa các tab và trang Cài đặt.
  final AppSettings _settings = AppSettings();
  final VoiceEngine _engine = VoiceEngine();
  final ConversationController _chat = ConversationController();
  final LearningController _learning = LearningController();
  int _tab = 0;

  @override
  void dispose() {
    _settings.dispose();
    _engine.dispose();
    _chat.dispose();
    _learning.dispose();
    super.dispose();
  }

  void _open(int tab) {
    // Đóng bàn phím của tab đang rời (ví dụ ô tìm kiếm trong Kho học tập).
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() => _tab = tab);
  }

  /// Trang Cài đặt chung, mở được từ góc phải của cả 4 tab.
  Future<void> _openSettings() async {
    FocusManager.instance.primaryFocus?.unfocus();
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => SettingsPage(
          settings: _settings,
          engine: _engine,
          chat: _chat,
          learning: _learning,
        ),
      ),
    );
    // Bộ lọc có thể vừa đổi: cập nhật dòng "Đang dùng" ở tab Trò chuyện.
    if (mounted) await _chat.refreshSettings();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: IndexedStack(
        index: _tab,
        children: [
          VoicePage(
            settings: _settings,
            engine: _engine,
            onOpenSettings: _openSettings,
          ),
          ConversationPage(
            active: _tab == 1,
            settings: _settings,
            chat: _chat,
            learning: _learning,
            onOpenSettings: _openSettings,
          ),
          FilesPage(
            settings: _settings,
            engine: _engine,
            active: _tab == 2,
            onOpenSettings: _openSettings,
          ),
          LearningPage(learning: _learning, onOpenSettings: _openSettings),
        ],
      ),
      bottomNavigationBar: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          // RAM/CPU của app so với cả máy, bấm để xem chi tiết.
          ListenableBuilder(
            listenable: _settings,
            builder: (_, _) => _settings.developer
                ? const ResourceBar()
                : const SizedBox.shrink(),
          ),
          NavigationBar(
            selectedIndex: _tab,
            onDestinationSelected: _open,
            destinations: const [
              NavigationDestination(
                icon: Icon(Icons.graphic_eq),
                label: 'Tách giọng',
              ),
              NavigationDestination(
                icon: Icon(Icons.forum),
                label: 'Trò chuyện',
              ),
              NavigationDestination(
                icon: Icon(Icons.folder_open),
                label: 'Lưu trữ',
              ),
              NavigationDestination(
                icon: Icon(Icons.school_outlined),
                label: 'Học tập',
              ),
            ],
          ),
        ],
      ),
    );
  }
}
