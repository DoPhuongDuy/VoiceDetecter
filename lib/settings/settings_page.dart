import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../conversation/conversation.dart';
import '../enrollment/enroll.dart';
import '../learning/learning.dart';
import '../separation/voice_engine.dart';
import 'app_settings.dart';

/// Nút Cài đặt ở góc phải của cả 4 tab.
class SettingsButton extends StatelessWidget {
  const SettingsButton({super.key, required this.onPressed});

  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) => IconButton(
    tooltip: 'Cài đặt',
    icon: const Icon(Icons.settings),
    onPressed: onPressed,
  );
}

/// Cài đặt chung của app, mỗi tab một mục. Đổi là áp dụng ngay.
class SettingsPage extends StatelessWidget {
  const SettingsPage({
    super.key,
    required this.settings,
    required this.engine,
    required this.chat,
    required this.learning,
  });

  final AppSettings settings;
  final VoiceEngine engine;
  final ConversationController chat;
  final LearningController learning;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Cài đặt')),
      body: SafeArea(
        child: ListenableBuilder(
          listenable: Listenable.merge([settings, engine, chat, learning]),
          builder: (context, _) => SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (engine.error ?? chat.error case final message?)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: Text(
                      message,
                      style: TextStyle(
                        color: Theme.of(context).colorScheme.error,
                      ),
                    ),
                  ),
                if (engine.busy)
                  const Padding(
                    padding: EdgeInsets.only(bottom: 12),
                    child: Text(
                      'App đang thu hoặc trò chuyện nên một số cài đặt tạm khóa.',
                    ),
                  ),
                const _Title(Icons.graphic_eq, 'Tách giọng'),
                _SeparationSettings(engine, notes: settings.developer),
                if (settings.developer) ...[
                  CheckboxListTile(
                    contentPadding: EdgeInsets.zero,
                    controlAffinity: ListTileControlAffinity.leading,
                    title: const Text('Debug ECAPA theo đoạn'),
                    subtitle: const Text(
                      'Sau khi tách, so giọng từng đoạn 2 giây trên bản gốc và bản đã tách. '
                      'Chậm hơn, không đổi kết quả tách hay lọc tiếng lọt.',
                    ),
                    value: settings.segmentProbe,
                    onChanged: engine.busy
                        ? null
                        : (v) => settings.setSegmentProbe(v ?? false),
                  ),
                  const SizedBox(height: 16),
                  _EnrollSettings(settings, busy: engine.busy),
                  const SizedBox(height: 16),
                  _ThreadSettings(settings),
                ],
                const Divider(height: 40),
                const _Title(Icons.forum, 'Trò chuyện'),
                _ChatSettings(chat),
                const Divider(height: 40),
                const _Title(Icons.folder_open, 'Lưu trữ'),
                const Text('Chưa có cài đặt.'),
                const Divider(height: 40),
                const _Title(Icons.school_outlined, 'Học tập'),
                _LearningSettings(learning, notes: settings.developer),
                const Divider(height: 40),
                SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  secondary: const Icon(Icons.developer_mode),
                  title: const Text('Dành cho nhà phát triển'),
                  value: settings.developer,
                  onChanged: settings.setDeveloper,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _Title extends StatelessWidget {
  const _Title(this.icon, this.text);

  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(bottom: 12),
    child: Row(
      children: [
        Icon(icon),
        const SizedBox(width: 12),
        Text(text, style: Theme.of(context).textTheme.titleLarge),
      ],
    ),
  );
}

class _SeparationSettings extends StatelessWidget {
  const _SeparationSettings(this.engine, {required this.notes});

  final VoiceEngine engine;

  /// Chế độ nhà phát triển: hiện chú thích kỹ thuật và nghe trực tiếp.
  final bool notes;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (!releaseLite)
          SegmentedButton<SeparatorModel>(
            segments: const [
              ButtonSegment(value: SeparatorModel.int8, label: Text('Nhanh')),
              ButtonSegment(value: SeparatorModel.fp32, label: Text('Gốc')),
            ],
            selected: {engine.model},
            onSelectionChanged: engine.busy
                ? null
                : (s) => engine.selectModel(s.single),
          ),
        if (notes)
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('Nghe trực tiếp'),
            subtitle: const Text(
              'Khi thu bằng micro, cần đeo tai nghe để tiếng không dội lại.',
            ),
            value: engine.listenLive,
            onChanged: engine.busy
                ? null
                : (v) => engine.setListenLive(value: v),
          ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Lọc thông cao 80 Hz'),
          subtitle: !notes
              ? null
              : const Text(
                  'Giảm tiếng gió, tiếng ù trước khi tách. Đăng ký mẫu giọng có cấu hình riêng.',
                ),
          value: engine.highPass,
          onChanged: engine.busy ? null : (v) => engine.setFilters(highPass: v),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Khuếch đại trước REAL-TSE'),
          subtitle: !notes
              ? null
              : const Text(
                  'Tăng mức giọng sau lọc thông cao, trước khi tách. Bản gốc lưu nguyên. Chỉ dùng cho Tách giọng.',
                ),
          value: engine.inputGain,
          onChanged: engine.busy
              ? null
              : (v) => engine.setInputGain(on: v ?? false),
        ),
        Row(
          children: [
            const SizedBox(width: 48),
            const Expanded(child: Text('Mức khuếch đại')),
            DbField(
              label: 'Mức khuếch đại',
              value: engine.inputGainDb,
              enabled: !engine.busy && engine.inputGain,
              onChanged: (v) => engine.setInputGain(db: v),
            ),
          ],
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Trả về mức gốc sau tách'),
          subtitle: !notes
              ? null
              : const Text(
                  'Chia lại đúng mức đã khuếch đại để bản đã tách to bằng bản gốc. '
                  'Bỏ tích thì giữ mức đã khuếch đại.',
                ),
          value: engine.gainRestore,
          onChanged: engine.busy || !engine.inputGain
              ? null
              : (v) => engine.setInputGain(restore: v ?? false),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Limiter chống vỡ tiếng'),
          subtitle: !notes
              ? null
              : const Text(
                  'Giảm mức tức thì khi sắp vượt đỉnh rồi trả về từ từ, không cắt đỉnh. '
                  'Dùng được cả khi tắt khuếch đại. Chỉ dùng cho Tách giọng.',
                ),
          value: engine.limiter,
          onChanged: engine.busy
              ? null
              : (v) => engine.setInputGain(limiter: v ?? false),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('RNNoise sau khi tách'),
          subtitle: !notes
              ? null
              : const Text(
                  'Dọn tiếng ồn nền còn sót trong giọng đã tách. So A/B: tích hoặc bỏ tích '
                  'rồi chọn “Tách lại” ở một phiên đã lưu.',
                ),
          value: engine.rnnoise,
          onChanged: engine.busy ? null : (v) => engine.setFilters(rnnoise: v),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Lọc tiếng người khác lọt vào'),
          subtitle: !notes
              ? null
              : const Text(
                  'Theo từng câu: bỏ câu mà tách giọng đã gần như xóa hết; nghi ngờ và câu đủ dài thì so giọng bằng ECAPA. '
                  'Kết quả từng câu hiện ở phần Kết quả.',
                ),
          value: engine.leakGate,
          onChanged: engine.busy ? null : (v) => engine.setLeakGate(v ?? true),
        ),
        if (notes)
          Text(
            'Ba bộ lọc này dùng cho cả tab Trò chuyện.',
            style: Theme.of(context).textTheme.bodySmall,
          ),
      ],
    );
  }
}

/// Bốn bước xử lý bản thu trước khi tạo mẫu giọng; dùng cho lần đăng ký hoặc xử lý lại kế tiếp.
class _EnrollSettings extends StatelessWidget {
  const _EnrollSettings(this.settings, {required this.busy});

  final AppSettings settings;
  final bool busy;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = settings.enrollConfig;
    final notes = settings.developer;
    Widget box(
      String title,
      String subtitle,
      bool value,
      EnrollConfig Function(bool) next,
    ) => CheckboxListTile(
      contentPadding: EdgeInsets.zero,
      dense: true,
      controlAffinity: ListTileControlAffinity.leading,
      title: Text(title),
      subtitle: notes ? Text(subtitle) : null,
      value: value,
      onChanged: busy
          ? null
          : (v) => settings.setEnrollConfig(next(v ?? false)),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text('Xử lý trước khi tạo mẫu', style: theme.textTheme.titleMedium),
        if (notes)
          Text(
            'Chạy lần lượt từ trên xuống. Chỉ dùng cho đăng ký, không đổi các tab khác.',
            style: theme.textTheme.bodySmall,
          ),
        box(
          '1. Thông cao 80 Hz',
          'Bớt tiếng gió và tiếng ù trầm',
          c.highPass,
          (v) => c.copyWith(highPass: v),
        ),
        Row(
          children: [
            const SizedBox(width: 48),
            const Expanded(child: Text('2. Khuếch đại, 0 là tắt')),
            DbField(
              label: 'Khuếch đại mẫu',
              value: c.gainDb,
              enabled: !busy,
              onChanged: (v) => settings.setEnrollConfig(
                settings.enrollConfig.copyWith(gainDb: v),
              ),
            ),
          ],
        ),
        box(
          '3. Limiter chống vỡ tiếng',
          'Giảm mức tức thì khi sắp vượt đỉnh rồi trả về từ từ, không cắt đỉnh. Dùng được cả khi tắt khuếch đại.',
          c.limiter,
          (v) => c.copyWith(limiter: v),
        ),
        box(
          '4. RNNoise',
          'Giảm tiếng ồn nền',
          c.rnnoise,
          (v) => c.copyWith(rnnoise: v),
        ),
        box(
          '5. Silero VAD',
          'Cắt đoạn không có lời',
          c.vad,
          (v) => c.copyWith(vad: v),
        ),
        box(
          '6. RMS Gate',
          'Cắt đoạn quá nhỏ',
          c.rmsGate,
          (v) => c.copyWith(rmsGate: v),
        ),
        if (!c.anyOn)
          Text(
            'Tắt hết: dùng nguyên bản thu gốc.',
            style: theme.textTheme.bodySmall,
          ),
        const SizedBox(height: 8),
        Row(
          children: [
            const Icon(Icons.timer_outlined, size: 20),
            const SizedBox(width: 8),
            const Text('Thời gian ghi âm'),
            Expanded(
              child: Slider(
                value: settings.recordSeconds.toDouble(),
                min: settings.recordMinSeconds.toDouble(),
                max: settings.recordMaxSeconds.toDouble(),
                divisions:
                    settings.recordMaxSeconds - settings.recordMinSeconds,
                label: '${settings.recordSeconds} giây',
                semanticFormatterCallback: (_) =>
                    'Thời gian ghi âm ${settings.recordSeconds} giây',
                onChanged: busy
                    ? null
                    : (v) => settings.setRecordSeconds(v.round()),
                onChangeEnd: (v) =>
                    settings.setRecordSeconds(v.round(), save: true),
              ),
            ),
            SizedBox(
              width: 40,
              child: Text(
                '${settings.recordSeconds} s',
                textAlign: TextAlign.end,
              ),
            ),
          ],
        ),
      ],
    );
  }
}

/// Số luồng ONNX của từng model, chỉ hiện ở chế độ nhà phát triển. Lưu khi thả tay, áp dụng từ phiên sau.
class _ThreadSettings extends StatelessWidget {
  const _ThreadSettings(this.settings);

  final AppSettings settings;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final cores = settings.cores;
    Widget row(String label, int value, void Function(int, bool) set) => Row(
      children: [
        Expanded(flex: 2, child: Text(label)),
        Expanded(
          flex: 3,
          child: cores <= 1
              ? const SizedBox.shrink()
              : Slider(
                  value: value.clamp(1, cores).toDouble(),
                  min: 1,
                  max: cores.toDouble(),
                  divisions: cores - 1,
                  label: '$value luồng',
                  semanticFormatterCallback: (_) => '$label $value luồng',
                  onChanged: (v) => set(v.round(), false),
                  onChangeEnd: (v) => set(v.round(), true),
                ),
        ),
        SizedBox(width: 40, child: Text('$value', textAlign: TextAlign.end)),
      ],
    );
    final isDefault =
        settings.separatorThreads == settings.defaultSeparatorThreads &&
        settings.encoderThreads == settings.defaultEncoderThreads;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text('Số luồng ONNX', style: theme.textTheme.titleMedium),
        Text(
          'Từ 1 đến $cores CPU của máy. Áp dụng từ phiên tách hoặc trò chuyện kế tiếp. Silero VAD luôn 1 luồng, STT 2 luồng.',
          style: theme.textTheme.bodySmall,
        ),
        row(
          'Tách giọng REAL-TSE',
          settings.separatorThreads,
          (v, save) => settings.setModelThreads(separator: v, save: save),
        ),
        row(
          'So giọng ECAPA',
          settings.encoderThreads,
          (v, save) => settings.setModelThreads(encoder: v, save: save),
        ),
        Align(
          alignment: Alignment.centerRight,
          child: TextButton.icon(
            icon: const Icon(Icons.restore),
            label: Text(
              'Về mặc định: ${settings.defaultSeparatorThreads} và ${settings.defaultEncoderThreads} luồng',
            ),
            onPressed: isDefault ? null : settings.resetModelThreads,
          ),
        ),
      ],
    );
  }
}

class _ChatSettings extends StatelessWidget {
  const _ChatSettings(this.chat);

  final ConversationController chat;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (chat.running)
          const Padding(
            padding: EdgeInsets.only(bottom: 12),
            child: Text('Dừng trò chuyện để đổi key, model và chờ im lặng.'),
          )
        else
          _KeyCard(chat),
        _SendMode(chat),
        _SpeechRate(chat),
        Row(
          children: [
            const Icon(Icons.hourglass_bottom, size: 20),
            const SizedBox(width: 8),
            const Text('Chờ im lặng'),
            Expanded(
              child: Slider(
                value: chat.silenceMs.toDouble(),
                min: 400,
                max: 1500,
                divisions: 11,
                label: '${chat.silenceMs} ms',
                onChanged: chat.running
                    ? null
                    : (v) => chat.setSilence(v.round()),
              ),
            ),
            SizedBox(
              width: 40,
              child: Text(
                '${(chat.silenceMs / 1000).toStringAsFixed(1)} s',
                textAlign: TextAlign.end,
              ),
            ),
          ],
        ),
      ],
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

/// Số từ AI thử dùng mỗi lượt và số câu trả lời để coi là đã học; thả tay là lưu.
class _LearningSettings extends StatefulWidget {
  const _LearningSettings(this.learning, {required this.notes});

  final LearningController learning;
  final bool notes;

  @override
  State<_LearningSettings> createState() => _LearningSettingsState();
}

class _LearningSettingsState extends State<_LearningSettings> {
  // Giá trị đang kéo; null thì theo giá trị đã lưu.
  int? _perReply;
  int? _toLearn;
  String? _error;

  Future<void> _save() async {
    final learning = widget.learning;
    final error = await learning.saveSettings(
      wordsPerReply: _perReply ?? learning.wordsPerReply,
      usesToLearn: _toLearn ?? learning.usesToLearn,
    );
    await learning.load();
    if (!mounted) return;
    setState(() {
      _error = error;
      _perReply = null;
      _toLearn = null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final perReply = _perReply ?? widget.learning.wordsPerReply;
    final toLearn = _toLearn ?? widget.learning.usesToLearn;
    final theme = Theme.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('Số từ đang học AI thử dùng mỗi lượt: $perReply'),
        Slider(
          value: perReply.toDouble(),
          max: 10,
          divisions: 10,
          label: '$perReply',
          onChanged: (v) => setState(() => _perReply = v.round()),
          onChangeEnd: (_) => unawaited(_save()),
        ),
        Text('Số câu trả lời có từ để coi là đã học: $toLearn'),
        Slider(
          value: toLearn.toDouble(),
          min: 1,
          max: 20,
          divisions: 19,
          label: '$toLearn',
          onChanged: (v) => setState(() => _toLearn = v.round()),
          onChangeEnd: (_) => unawaited(_save()),
        ),
        if (_error case final message?)
          Text(message, style: TextStyle(color: theme.colorScheme.error)),
        if (widget.notes)
          Text(
            'Mỗi câu trả lời chỉ tính tối đa 1 lần cho mỗi từ, và chỉ khi từ thật sự có trong câu.',
            style: theme.textTheme.bodySmall,
          ),
      ],
    );
  }
}

/// Ô nhập mức khuếch đại 0–40 dB. Nhập số là lưu ngay (quá 40 thì lấy 40); rời ô thì hiện lại giá trị đã lưu.
class DbField extends StatefulWidget {
  const DbField({
    required this.label,
    required this.value,
    required this.enabled,
    required this.onChanged,
    super.key,
  });

  final String label;
  final int value;
  final bool enabled;
  final ValueChanged<int> onChanged;

  @override
  State<DbField> createState() => _DbFieldState();
}

class _DbFieldState extends State<DbField> {
  late final _text = TextEditingController(text: '${widget.value}');
  final _focus = FocusNode();

  @override
  void initState() {
    super.initState();
    _focus.addListener(() {
      if (!_focus.hasFocus) _show();
    });
  }

  @override
  void didUpdateWidget(DbField old) {
    super.didUpdateWidget(old);
    if (!_focus.hasFocus) _show();
  }

  void _show() {
    final t = '${widget.value}';
    if (_text.text != t) _text.text = t;
  }

  @override
  void dispose() {
    _text.dispose();
    _focus.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => SizedBox(
    width: 112,
    child: Semantics(
      label: widget.label,
      child: TextField(
        controller: _text,
        focusNode: _focus,
        enabled: widget.enabled,
        keyboardType: TextInputType.number,
        textAlign: TextAlign.end,
        inputFormatters: [
          FilteringTextInputFormatter.digitsOnly,
          LengthLimitingTextInputFormatter(2),
        ],
        decoration: const InputDecoration(
          isDense: true,
          suffixText: 'dB',
          hintText: '0–40',
          border: OutlineInputBorder(),
        ),
        onChanged: (t) {
          final v = int.tryParse(t);
          if (v != null) widget.onChanged(v.clamp(0, VoiceEngine.gainMaxDb));
        },
        onSubmitted: (_) => _show(),
      ),
    ),
  );
}
