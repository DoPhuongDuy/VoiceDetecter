import 'package:material_ui/material_ui.dart';

import '../learning/learning.dart';
import '../learning/learning_page.dart';
import '../learning/save_sheet.dart';
import 'conversation.dart';

class ConversationPage extends StatefulWidget {
  const ConversationPage({super.key, this.active = true});

  /// Tab đang mở; lần đầu mở thì bắt đầu kết nối chat.
  final bool active;

  @override
  State<ConversationPage> createState() => _ConversationPageState();
}

class _ConversationPageState extends State<ConversationPage> {
  final ConversationController _chat = ConversationController();
  final LearningController _learning = LearningController();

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
  void dispose() {
    _chat.dispose();
    _learning.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Trò chuyện'),
        actions: [
          IconButton(
            tooltip: 'Kho học tập',
            icon: const Icon(Icons.school_outlined),
            onPressed: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => LearningPage(learning: _learning),
              ),
            ),
          ),
        ],
      ),
      body: SafeArea(
        child: ListenableBuilder(
          listenable: _chat,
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
                      if (!chat.running) _KeyCard(chat),
                      if (chat.hasKey) _LinkStatus(chat),
                      _SendMode(chat),
                      _SpeechRate(chat),
                      _Controls(chat),
                    ],
                  ),
                ),
                const Divider(height: 24),
                Expanded(
                  child: _Transcript(chat.messages, learning: _learning),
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

/// Nhập, kiểm tra và đổi Gemini API key; chọn model.
class _KeyCard extends StatefulWidget {
  const _KeyCard(this.chat);

  final ConversationController chat;

  @override
  State<_KeyCard> createState() => _KeyCardState();
}

class _KeyCardState extends State<_KeyCard> {
  final _key = TextEditingController();
  bool _editing = false;

  @override
  void dispose() {
    _key.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    await widget.chat.save(key: _key.text);
    if (widget.chat.error == null) {
      _key.clear();
      setState(() => _editing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final chat = widget.chat;
    final theme = Theme.of(context);
    if (!chat.hasKey || _editing) {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          TextField(
            controller: _key,
            obscureText: true,
            autocorrect: false,
            enableSuggestions: false,
            decoration: const InputDecoration(
              labelText: 'Gemini API key',
              helperText: 'Chỉ lưu trên điện thoại này và chỉ gửi tới Google.',
              border: OutlineInputBorder(),
            ),
            onSubmitted: (_) => _save(),
          ),
          const SizedBox(height: 8),
          Row(
            mainAxisAlignment: MainAxisAlignment.end,
            children: [
              if (_editing)
                TextButton(
                  onPressed: () => setState(() => _editing = false),
                  child: const Text('Hủy'),
                ),
              FilledButton(
                onPressed: chat.saving ? null : _save,
                child: Text(chat.saving ? 'Đang kiểm tra…' : 'Lưu key'),
              ),
            ],
          ),
          const SizedBox(height: 12),
        ],
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Expanded(
              child: Text(
                'Gemini key •••• ${chat.keyHint}',
                style: theme.textTheme.bodyLarge,
              ),
            ),
            TextButton(
              onPressed: () => setState(() => _editing = true),
              child: const Text('Đổi'),
            ),
            TextButton(onPressed: chat.forgetKey, child: const Text('Xóa')),
          ],
        ),
        if (chat.models.isNotEmpty)
          DropdownButtonFormField<String>(
            initialValue: chat.models.contains(chat.model) ? chat.model : null,
            isExpanded: true,
            decoration: const InputDecoration(
              labelText: 'Model',
              border: OutlineInputBorder(),
            ),
            items: [
              for (final m in chat.models)
                DropdownMenuItem(value: m, child: Text(m)),
            ],
            onChanged: chat.saving ? null : (m) => chat.save(model: m),
          ),
        const SizedBox(height: 12),
      ],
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
        'Đã kết nối ${chat.linkModel} (${chat.linkLatencyMs} ms)',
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

/// Thanh chỉnh tốc độ đọc câu trả lời.
class _SpeechRate extends StatelessWidget {
  const _SpeechRate(this.chat);

  final ConversationController chat;

  @override
  Widget build(BuildContext context) {
    final rate = '${chat.speechRate.toStringAsFixed(1)}×';
    return Row(
      children: [
        const Icon(Icons.speed, size: 20),
        const SizedBox(width: 8),
        const Text('Tốc độ đọc'),
        Expanded(
          child: Slider(
            value: chat.speechRate,
            min: 0.5,
            max: 2,
            divisions: 15,
            label: rate,
            semanticFormatterCallback: (_) => 'Tốc độ đọc $rate',
            onChanged: chat.setSpeechRate,
            onChangeEnd: (_) => chat.saveSpeechRate(),
          ),
        ),
        SizedBox(width: 40, child: Text(rate, textAlign: TextAlign.end)),
      ],
    );
  }
}

/// Chọn gửi văn bản ASR hay gửi thẳng giọng nói cho Gemini.
class _SendMode extends StatelessWidget {
  const _SendMode(this.chat);

  final ConversationController chat;

  @override
  Widget build(BuildContext context) {
    return SegmentedButton<bool>(
      segments: const [
        ButtonSegment(
          value: false,
          icon: Icon(Icons.short_text),
          label: Text('Gửi văn bản'),
        ),
        ButtonSegment(
          value: true,
          icon: Icon(Icons.mic),
          label: Text('Gửi giọng nói'),
        ),
      ],
      selected: {chat.sendAudio},
      onSelectionChanged: (s) => chat.setSendAudio(s.first),
    );
  }
}

class _Controls extends StatelessWidget {
  const _Controls(this.chat);

  final ConversationController chat;

  static String _status(ConversationController chat) {
    final what = switch (chat.phase) {
      ConversationPhase.listening => 'Đang nghe',
      ConversationPhase.hearing => 'Bạn đang nói…',
      ConversationPhase.thinking => 'Đang chép lời và nghĩ…',
      ConversationPhase.speaking => 'Đang đọc trả lời',
    };
    if (chat.micYielded)
      return 'Đã nhường micro cho ứng dụng khác. Sẽ tự tiếp tục khi micro rảnh.';
    return chat.paused ? 'Tạm dừng. Gọi "Duy" để tiếp tục. ($what)' : what;
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    if (!chat.running) {
      final blocker = !chat.enrolled
          ? 'Hãy đăng ký giọng ở tab Tách giọng trước.'
          : !chat.hasKey
          ? 'Hãy nhập Gemini API key trước.'
          : chat.busyElsewhere
          ? 'Tab Tách giọng đang dùng micro.'
          : !chat.connected
          ? 'Chờ kết nối xong rồi mới bắt đầu được.'
          : null;
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              const Text('Chờ im lặng'),
              Expanded(
                child: Slider(
                  value: chat.silenceMs.toDouble(),
                  min: 400,
                  max: 1500,
                  divisions: 11,
                  label: '${chat.silenceMs} ms',
                  onChanged: (v) => chat.setSilence(v.round()),
                ),
              ),
              Text('${(chat.silenceMs / 1000).toStringAsFixed(1)} s'),
            ],
          ),
          // Chỉ hiện những thứ sẽ được dùng (chỉnh bộ lọc và lọc tiếng lọt ở tab Tách giọng).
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
          TextButton(
            onPressed: chat.connected && !chat.busyElsewhere
                ? () => chat.start(selfTest: true)
                : null,
            child: const Text(
              'Tự kiểm tra bằng giọng máy đọc (không cần micro)',
            ),
          ),
          TextButton(
            onPressed: chat.connected && !chat.busyElsewhere
                ? () => chat.start(selfTest: true, script: 'learning')
                : null,
            child: const Text('Tự kiểm tra Kho học tập (lệnh giọng nói)'),
          ),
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
