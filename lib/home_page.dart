import 'package:material_ui/material_ui.dart';

import 'conversation/conversation_page.dart';
import 'monitoring/system_stats.dart';
import 'separation/voice_page.dart';

/// Hai tab: thử tách giọng và trò chuyện. Cả hai luôn sống để giữ trạng thái khi đổi tab.
class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  int _tab = 0;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: IndexedStack(
        index: _tab,
        children: [
          const VoicePage(),
          ConversationPage(active: _tab == 1),
        ],
      ),
      bottomNavigationBar: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          // RAM/CPU của app so với cả máy, bấm để xem chi tiết.
          const ResourceBar(),
          NavigationBar(
            selectedIndex: _tab,
            onDestinationSelected: (i) => setState(() => _tab = i),
            destinations: const [
              NavigationDestination(
                icon: Icon(Icons.graphic_eq),
                label: 'Tách giọng',
              ),
              NavigationDestination(
                icon: Icon(Icons.forum),
                label: 'Trò chuyện',
              ),
            ],
          ),
        ],
      ),
    );
  }
}
