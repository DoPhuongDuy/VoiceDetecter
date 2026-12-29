import 'package:material_ui/material_ui.dart';

import '../learning/learning.dart';
import '../learning/save_sheet.dart';
import '../settings/app_settings.dart';
import '../settings/settings_page.dart';
import 'conversation.dart';

class ConversationPage extends StatefulWidget {
  const ConversationPage({
    super.key,
    this.active = true,
    required this.settings,
    required this.chat,
    required this.learning,
    required this.onOpenSettings,
  });

  /// Tab đang mở; lần đầu mở thì bắt đầu kết nối chat.
  final bool active;

  final AppSettings settings;
  final ConversationController chat;

  /// Kho học tập dùng chung với tab Học tập.
  final LearningController learning;
  final VoidCallback onOpenSettings;

  @override
  State<ConversationPage> createState() => _ConversationPageState();
}

class _ConversationPageState extends State<ConversationPage> {
  ConversationController get _chat => widget.chat;

  @override
  void initState() {
    super.initState();
    if (widget.active) _chat.connect();
  }

  @override
  void didUpdateWidget(ConversationPage old) {
    super.didUpdateWidget(old);
    if (widget.active && !old.active) _chat.connect();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Trò chuyện'),
        actions: [SettingsButton(onPressed: widget.onOpenSettings)],
      ),
      body: SafeArea(
        child: ListenableBuilder(
          listenable: Listenable.merge([_chat, widget.settings]),
          builder: (context, _) {
            final chat = _chat;
            return Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 0),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      if (chat.error case final message?)
                        _Banner(message, error: true),
                      if (chat.warning case final message?) _Banner(message),
                      if (chat.hasKey) _LinkStatus(chat),
                      _Controls(chat, developer: widget.settings.developer),
                    ],
                  ),
                ),
                const Divider(height: 24),
                Expanded(
                  child: _Transcript(chat.messages, learning: widget.learning),
                ),
              ],
            );
          },
        ),
      ),
    );
  }
}

class _Banner extends StatelessWidget {
  const _Banner(this.message, {this.error = false});

  final String message;
  final bool error;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Container(
      margin: const EdgeInsets.only(bottom: 12),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: error ? colors.errorContainer : colors.secondaryContainer,
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        message,
        style: TextStyle(
          color: error ? colors.onErrorContainer : colors.onSecondaryContainer,
        ),
      ),
    );
  }
}

/// Trạng thái kết nối chat, kèm nút thử lại khi lỗi.
class _LinkStatus extends StatelessWidget {
  const _LinkStatus(this.chat);

  final ConversationController chat;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final (Widget icon, String text) = switch (chat.link) {
      ChatLink.connecting => (
        const SizedBox.square(
          dimension: 18,
          child: CircularProgressIndicator(strokeWidth: 2),
        ),
        'Đang kết nối và nạp model…',
      ),
      ChatLink.ready => (
        Icon(Icons.cloud_done, color: colors.primary, size: 20),
        'Đã kết nối ${chat.linkModel} · ${chat.linkLatencyMs} ms',
      ),
      ChatLink.failed => (
        Icon(Icons.cloud_off, color: colors.error, size: 20),
        'Chưa kết nối được: ${chat.linkMessage ?? 'lỗi mạng'}',
      ),
      ChatLink.none => (
        Icon(Icons.cloud_outlined, color: colors.outline, size: 20),
        'Chưa kết nối',
      ),
    };
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Row(
        children: [
          icon,
          const SizedBox(width: 8),
          Expanded(child: Text(text)),
          if (chat.link == ChatLink.failed || chat.link == ChatLink.none)
            TextButton(
              onPressed: () => chat.connect(force: true),
              child: const Text('Thử lại'),
            ),
        ],
      ),
    );
  }
}

class _Controls extends StatelessWidget {
  const _Controls(this.chat, {required this.developer});

  final ConversationController chat;
  final bool developer;

  static String _status(ConversationController chat) {
    final what = switch (chat.phase) {
      ConversationPhase.listening => 'Đang nghe',
      ConversationPhase.hearing => 'Bạn đang nói…',
      ConversationPhase.thinking => 'Đang chép lời và nghĩ…',
      ConversationPhase.speaking => 'Đang đọc trả lời',
    };
    if (chat.micYielded)
      return 'Đã nhường micro cho ứng dụng khác. Sẽ tự tiếp tục khi micro rảnh.';
    return chat.paused ? 'Tạm dừng. Gọi "Duy" để tiếp tục. $what' : what;
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    if (!chat.running) {
      final blocker = !chat.enrolled
          ? 'Hãy đăng ký giọng ở tab Tách giọng trước.'
          : !chat.hasKey
          ? 'Hãy nhập Gemini API key trong Cài đặt trước.'
          : chat.busyElsewhere
          ? 'Tab Tách giọng đang dùng micro.'
          : !chat.connected
          ? 'Chờ kết nối xong rồi mới bắt đầu được.'
          : null;
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          // Chỉ hiện những thứ sẽ được dùng (chỉnh trong Cài đặt).
          if (developer)
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: Text(
                'Đang dùng: ${chat.activeFeatures.join(' · ')}',
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ),
          FilledButton.icon(
            onPressed: blocker == null ? chat.start : null,
            icon: const Icon(Icons.forum),
            label: const Text('Bắt đầu trò chuyện'),
          ),
          if (blocker != null) ...[
            const SizedBox(height: 8),
            Text(blocker, textAlign: TextAlign.center),
          ],
          if (developer && !releaseLite) ...[
            TextButton(
              onPressed: chat.connected && !chat.busyElsewhere
                  ? () => chat.start(selfTest: true)
                  : null,
              child: const Text('Tự kiểm tra bằng giọng máy đọc'),
            ),
            TextButton(
              onPressed: chat.connected && !chat.busyElsewhere
                  ? () => chat.start(selfTest: true, script: 'learning')
                  : null,
              child: const Text('Tự kiểm tra Kho học tập'),
            ),
          ],
        ],
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Icon(
              chat.micYielded
                  ? Icons.mic_off
                  : (chat.paused ? Icons.pause_circle : Icons.graphic_eq),
              color: chat.micYielded
                  ? colors.error
                  : (chat.paused ? colors.outline : colors.primary),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                _status(chat),
                style: Theme.of(context).textTheme.titleMedium,
              ),
            ),
          ],
        ),
        const SizedBox(height: 8),
        Semantics(
          label: 'Mức chắc chắn có tiếng nói',
          value: '${(chat.voice * 100).round()}%',
          child: LinearProgressIndicator(
            value: chat.voice,
            minHeight: 8,
            borderRadius: BorderRadius.circular(4),
          ),
        ),
        if (chat.partial.isNotEmpty) ...[
          const SizedBox(height: 12),
          Text(
            chat.partial,
            style: Theme.of(context).textTheme.bodyLarge
                ?.copyWith(fontStyle: FontStyle.italic),
          ),
        ],
        const SizedBox(height: 12),
        OutlinedButton.icon(
          onPressed: chat.stop,
          icon: const Icon(Icons.stop),
          label: const Text('Kết thúc'),
        ),
      ],
    );
  }
}

class _Transcript extends StatelessWidget {
  const _Transcript(this.messages, {required this.learning});

  final LearningController learning;

  static String? _note(ChatMessage m) {
    if (m.fromUser) {
      if (!m.sent) return 'Không gửi (đang tạm dừng)';
      return m.voice ? 'Đã gửi giọng nói' : null;
    }
    final notes = [
      if (m.pause) 'Đã tạm dừng',
      if (m.language case final lang? when lang != 'vi') 'Đọc bằng: $lang',
    ];
    return notes.isEmpty ? null : notes.join(' · ');
  }

  final List<ChatMessage> messages;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    if (messages.isEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Text(
            'Nói một câu rồi ngừng, app sẽ tự gửi. Nói "tạm dừng" để nghỉ, gọi "Duy" để tiếp tục.',
            textAlign: TextAlign.center,
            style: theme.textTheme.bodyMedium?.copyWith(
              color: colors.onSurfaceVariant,
            ),
          ),
        ),
      );
    }
    return ListView.builder(
      reverse: true,
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
      itemCount: messages.length,
      itemBuilder: (context, i) {
        final m = messages[messages.length - 1 - i];
        if (m.isNote) {
          // Thông báo nhỏ của app (đã lưu từ, AI đã dùng từ đang học...).
          return Padding(
            padding: const EdgeInsets.symmetric(vertical: 4),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(Icons.school_outlined, size: 14, color: colors.primary),
                const SizedBox(width: 6),
                Flexible(
                  child: Text(
                    m.text,
                    style: theme.textTheme.labelMedium?.copyWith(
                      color: colors.primary,
                    ),
                  ),
                ),
              ],
            ),
          );
        }
        final canSave = !m.fromUser && m.text.isNotEmpty;
        final background = m.fromUser
            ? (m.sent
                  ? colors.primaryContainer
                  : colors.surfaceContainerHighest)
            : colors.surfaceContainer;
        final foreground = m.fromUser && m.sent
            ? colors.onPrimaryContainer
            : colors.onSurface;
        return Align(
          alignment: m.fromUser ? Alignment.centerRight : Alignment.centerLeft,
          child: GestureDetector(
            // Nhấn giữ tin nhắn AI để lưu câu / chọn từ vào Kho học tập.
            onLongPress: canSave
                ? () => showSaveSheet(context, learning, m.text)
                : null,
            child: Container(
              margin: const EdgeInsets.symmetric(vertical: 4),
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
              constraints: BoxConstraints(
                maxWidth: MediaQuery.sizeOf(context).width * 0.8,
              ),
              decoration: BoxDecoration(
                color: background,
                borderRadius: BorderRadius.circular(16),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(m.text, style: TextStyle(color: foreground)),
                  if (_note(m) case final note?)
                    Padding(
                      padding: const EdgeInsets.only(top: 4),
                      child: Text(
                        note,
                        style: theme.textTheme.labelSmall?.copyWith(
                          color: colors.onSurfaceVariant,
                        ),
                      ),
                    ),
                  if (canSave)
                    Align(
                      alignment: Alignment.centerRight,
                      child: TextButton.icon(
                        style: TextButton.styleFrom(
                          visualDensity: VisualDensity.compact,
                        ),
                        icon: const Icon(Icons.bookmark_add_outlined, size: 18),
                        label: const Text('Lưu'),
                        onPressed: () =>
                            showSaveSheet(context, learning, m.text),
                      ),
                    ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}
