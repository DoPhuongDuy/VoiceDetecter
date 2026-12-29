import 'dart:math' as math;

import 'package:material_ui/material_ui.dart';

import '../separation/voice_engine.dart';
import '../storage/test_data.dart';
import 'enroll.dart';
import 'enroll_debug.dart';

/// Màn hình đăng ký mẫu giọng: thu, xem chất lượng, thử cấu hình, rồi mới lưu khi xác nhận.
/// [from] khác null: mở bản ghi gốc của mẫu đó để thử cấu hình khác và lưu thành mẫu mới.
class EnrollPage extends StatefulWidget {
  const EnrollPage({required this.engine, this.from, super.key});

  final VoiceEngine engine;
  final VoiceProfile? from;

  @override
  State<EnrollPage> createState() => _EnrollPageState();
}

class _EnrollPageState extends State<EnrollPage> {
  final _controller = EnrollController();
  late final _name = TextEditingController(
    text: (widget.from ?? widget.engine.selectedProfile)?.name ?? 'Tôi',
  );

  VoiceEngine get _engine => widget.engine;

  @override
  void initState() {
    super.initState();
    _controller.addListener(_leaveWhenSaved);
    if (widget.from case final p?) _controller.open(p.id);
  }

  void _leaveWhenSaved() {
    if (!_controller.saved || !mounted) return;
    _controller.removeListener(_leaveWhenSaved);
    ScaffoldMessenger.maybeOf(context)?.showSnackBar(
      const SnackBar(content: Text('Đã lưu mẫu mới và chọn mẫu này.')),
    );
    Navigator.of(context).pop();
  }

  @override
  void dispose() {
    _controller.dispose();
    _name.dispose();
    super.dispose();
  }

  Future<void> _confirmLeave() async {
    final leave = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Bỏ bản thu này?'),
        content: const Text('Bản thu chưa được lưu thành mẫu giọng.'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Ở lại'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Bỏ'),
          ),
        ],
      ),
    );
    if ((leave ?? false) && mounted) Navigator.of(context).pop();
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([_controller, _engine]),
      builder: (context, _) {
        final draft = _controller.draft;
        final state = _engine.state;
        final live =
            state == EngineState.countdown || state == EngineState.enrolling;
        return PopScope(
          // Chỉ bản vừa thu mới mất khi thoát; bản mở từ mẫu cũ vẫn còn nguyên trong mẫu đó.
          canPop: draft == null || draft.fromSaved || _controller.saved,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop) _confirmLeave();
          },
          child: Scaffold(
            appBar: AppBar(
              title: Text(
                widget.from == null
                    ? 'Đăng ký mẫu giọng'
                    : 'Xử lý lại ${widget.from!.title}',
              ),
            ),
            body: SafeArea(
              child: SingleChildScrollView(
                padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    if (_controller.error case final message?)
                      _Note(message, QualityLevel.bad),
                    if (live)
                      _Live(_controller, _engine)
                    else ...[
                      if (draft == null && widget.from == null) ..._intro(),
                      if (state == EngineState.processing)
                        const Padding(
                          padding: EdgeInsets.symmetric(vertical: 16),
                          child: LinearProgressIndicator(),
                        ),
                      _ConfigSection(_controller, busy: _engine.busy),
                      if (draft != null)
                        ..._review(draft)
                      else if (widget.from == null)
                        _startButton('Bắt đầu thu âm'),
                    ],
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }

  List<Widget> _intro() => [
    TextField(
      controller: _name,
      decoration: const InputDecoration(labelText: 'Giọng của ai?'),
    ),
    const SizedBox(height: 12),
    const Text(
      'Chỉ một người nói, ở chỗ yên tĩnh, điện thoại cách miệng khoảng một gang tay. '
      'Sau khi bấm bắt đầu, bạn có 3 giây chuẩn bị rồi nói liên tục '
      '${VoiceEngine.enrollSeconds} giây.',
    ),
    const SizedBox(height: 16),
  ];

  Widget _startButton(String label) => Padding(
    padding: const EdgeInsets.only(top: 16),
    child: FilledButton.icon(
      icon: const Icon(Icons.mic),
      label: Text(label),
      onPressed: _engine.busy
          ? null
          : () {
              FocusScope.of(context).unfocus();
              _controller.start(_name.text);
            },
    ),
  );

  List<Widget> _review(EnrollDraft draft) {
    final busy = _engine.busy;
    final changed = _controller.configChanged;
    return [
      if (changed)
        Padding(
          padding: const EdgeInsets.only(top: 8),
          child: FilledButton.tonalIcon(
            icon: const Icon(Icons.refresh),
            label: const Text('Chạy lại từ bản gốc với cấu hình này'),
            onPressed: busy ? null : _controller.reprocess,
          ),
        ),
      const Divider(height: 32),
      if (draft.blockReason case final reason?)
        _Note('Chưa lưu được: $reason', QualityLevel.bad),
      for (final a in draft.advice) _Note(a.text, a.level),
      if (draft.canSave && draft.advice.isEmpty)
        const _Note(
          'Bản thu đạt mọi mức kiểm tra đang dùng.',
          QualityLevel.good,
        ),
      _QualityTable(draft),
      const SizedBox(height: 8),
      Row(
        children: [
          for (final (processed, label) in const [
            (false, 'Nghe gốc'),
            (true, 'Nghe sau xử lý'),
          ])
            Expanded(
              child: TextButton.icon(
                icon: Icon(
                  _engine.playingFile != null &&
                          _engine.playingFile ==
                              (processed
                                  ? _controller.processedPath
                                  : _controller.rawPath)
                      ? Icons.stop_circle_outlined
                      : Icons.play_circle_outline,
                ),
                label: Text(label),
                onPressed: busy
                    ? null
                    : () => _controller.togglePlay(
                        processed: processed,
                        playing: _engine.playingFile,
                      ),
              ),
            ),
        ],
      ),
      _Timing(draft, _controller.metrics),
      if (showEnrollDebug) ...[
        const Divider(height: 32),
        EnrollDebugSection(controller: _controller, draft: draft, busy: busy),
      ],
      const Divider(height: 32),
      FilledButton.icon(
        icon: const Icon(Icons.save_outlined),
        label: Text('Lưu thành mẫu mới của ${draft.name}'),
        onPressed: busy || changed || !draft.canSave ? null : _controller.save,
      ),
      if (changed)
        const Padding(
          padding: EdgeInsets.only(top: 6),
          child: Text('Cấu hình đã đổi. Hãy chạy lại trước khi lưu.'),
        ),
      if (widget.from == null) _startButton('Thu lại'),
    ];
  }
}

/// Đếm ngược và lúc đang thu.
class _Live extends StatelessWidget {
  const _Live(this.controller, this.engine);

  final EnrollController controller;
  final VoiceEngine engine;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final counting = engine.state == EngineState.countdown;
    final left = math.max(0, VoiceEngine.enrollSeconds - engine.elapsed);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const SizedBox(height: 48),
        Text(
          counting ? 'Chuẩn bị nói' : 'Đang thu, hãy nói liên tục',
          textAlign: TextAlign.center,
          style: theme.textTheme.titleLarge,
        ),
        const SizedBox(height: 16),
        Text(
          counting ? '${controller.countdown}' : '$left giây',
          textAlign: TextAlign.center,
          style: counting
              ? theme.textTheme.displayLarge
              : theme.textTheme.displaySmall,
        ),
        const SizedBox(height: 16),
        if (counting)
          const Text('Micro chưa mở.', textAlign: TextAlign.center)
        else
          LinearProgressIndicator(value: math.min(1, engine.level * 6)),
        const SizedBox(height: 32),
        if (!counting)
          FilledButton(
            onPressed: controller.finish,
            child: const Text('Xong sớm'),
          ),
        const SizedBox(height: 8),
        OutlinedButton(onPressed: controller.cancel, child: const Text('Hủy')),
      ],
    );
  }
}

class _ConfigSection extends StatelessWidget {
  const _ConfigSection(this.controller, {required this.busy});

  final EnrollController controller;
  final bool busy;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final c = controller.config;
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
      subtitle: Text(subtitle),
      value: value,
      onChanged: busy ? null : (v) => controller.setConfig(next(v ?? false)),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text('Xử lý trước khi tạo mẫu', style: theme.textTheme.titleMedium),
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
        box(
          '2. RNNoise',
          'Giảm tiếng ồn nền',
          c.rnnoise,
          (v) => c.copyWith(rnnoise: v),
        ),
        box(
          '3. Silero VAD',
          'Cắt đoạn không có lời',
          c.vad,
          (v) => c.copyWith(vad: v),
        ),
        box(
          '4. RMS Gate',
          'Cắt đoạn quá nhỏ (cách đăng ký trước đây)',
          c.rmsGate,
          (v) => c.copyWith(rmsGate: v),
        ),
        if (!c.anyOn)
          Text(
            'Tắt hết: dùng nguyên bản thu gốc.',
            style: theme.textTheme.bodySmall,
          ),
      ],
    );
  }
}

Color _levelColor(BuildContext context, QualityLevel level) {
  final colors = Theme.of(context).colorScheme;
  final dark = Theme.of(context).brightness == Brightness.dark;
  return switch (level) {
    QualityLevel.good =>
      dark ? const Color(0xFF81C784) : const Color(0xFF2E7D32),
    QualityLevel.warn =>
      dark ? const Color(0xFFFFB74D) : const Color(0xFF9A5B00),
    QualityLevel.bad => colors.error,
    QualityLevel.unknown => colors.onSurfaceVariant,
  };
}

class _Note extends StatelessWidget {
  const _Note(this.text, this.level);

  final String text;
  final QualityLevel level;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(bottom: 10),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Icon(
          switch (level) {
            QualityLevel.good => Icons.check_circle_outline,
            QualityLevel.bad => Icons.error_outline,
            _ => Icons.warning_amber,
          },
          size: 20,
          color: _levelColor(context, level),
        ),
        const SizedBox(width: 8),
        Expanded(child: Text(text)),
      ],
    ),
  );
}

/// Bảng số đo: bản gốc bên trái, bản sau xử lý bên phải.
class _QualityTable extends StatelessWidget {
  const _QualityTable(this.draft);

  final EnrollDraft draft;

  static String _f(double? v, String unit, [int digits = 1]) =>
      v == null ? 'thiếu dữ liệu' : '${v.toStringAsFixed(digits)}$unit';

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final small = theme.textTheme.bodySmall;
    TableRow row(
      String label,
      String Function(EnrollQuality) value, [
      QualityLevel Function(EnrollQuality)? level,
    ]) => TableRow(
      children: [
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 5),
          child: Text(label, style: small),
        ),
        for (final q in [draft.raw, draft.processed])
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 5, horizontal: 4),
            child: Text(
              value(q),
              style: level == null
                  ? null
                  : TextStyle(color: _levelColor(context, level(q))),
            ),
          ),
      ],
    );
    final notes = {
      if (draft.raw.snrNote ?? draft.processed.snrNote case final n?) 'SNR: $n',
      if (draft.raw.consistencyNote ?? draft.processed.consistencyNote
          case final n?)
        'Nhất quán giọng: $n',
    };
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Table(
          columnWidths: const {
            0: FlexColumnWidth(1.2),
            1: FlexColumnWidth(),
            2: FlexColumnWidth(),
          },
          defaultVerticalAlignment: TableCellVerticalAlignment.middle,
          children: [
            TableRow(
              children: [
                const SizedBox(),
                for (final t in const ['Gốc', 'Sau xử lý'])
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    child: Text(t, style: theme.textTheme.labelLarge),
                  ),
              ],
            ),
            row('Thời lượng', (q) => _f(q.seconds, ' s')),
            row(
              'Lời nói (VAD)',
              (q) =>
                  '${_f(q.speechSeconds, ' s')} (${(q.speechRatio * 100).toStringAsFixed(0)}%)',
              (q) => q.speechLevel,
            ),
            row('SNR ước lượng', (q) => _f(q.snrDb, ' dB'), (q) => q.snrLevel),
            row(
              'Nhất quán giọng',
              (q) => q.consistency == null
                  ? 'thiếu dữ liệu'
                  : '${q.consistency!.toStringAsFixed(2)} (thấp nhất ${q.consistencyMin!.toStringAsFixed(2)})',
              (q) => q.consistencyLevel,
            ),
            row(
              'Vỡ tiếng',
              (q) => _f(q.clippingPercent, '%', 2),
              (q) => q.clippingLevel,
            ),
            row(
              'Gió, ù trầm',
              (q) => _f(q.windPercent, '%'),
              (q) => q.windLevel,
            ),
            row('RMS cả bản', (q) => _f(q.rmsDb, ' dBFS')),
            row('RMS lúc nói', (q) => _f(q.speechRmsDb, ' dBFS')),
            row('Đỉnh', (q) => _f(q.peakDb, ' dBFS')),
          ],
        ),
        const SizedBox(height: 4),
        for (final n in notes) Text(n, style: small),
        Text(
          'SNR, gió, vỡ tiếng, RMS và đỉnh đo trước khi cắt im lặng. RNNoise làm SNR sau xử lý cao lên '
          'nhưng không có nghĩa giọng thu tốt hơn.',
          style: small,
        ),
      ],
    );
  }
}

class _Timing extends StatelessWidget {
  const _Timing(this.draft, this.metrics);

  final EnrollDraft draft;
  final EnrollMetrics? metrics;

  @override
  Widget build(BuildContext context) {
    const names = {
      'highPass': 'thông cao',
      'rnnoise': 'RNNoise',
      'vad': 'VAD',
      'rmsGate': 'RMS Gate',
    };
    return Text(
      [
        for (final e in draft.stepMs.entries)
          '${names[e.key] ?? e.key} ${e.value.toStringAsFixed(0)} ms',
        'chấm điểm ${draft.evalMs.toStringAsFixed(0)} ms',
        'ECAPA ${draft.embedMs.toStringAsFixed(0)} ms',
        if (metrics case final m?) ...[
          'tổng ${(m.totalMs / 1000).toStringAsFixed(1)} s',
          if (m.cpuPercent case final v?) 'CPU ${v.toStringAsFixed(0)}%',
          if (m.ramMb case final v?) 'RAM ${v.toStringAsFixed(0)} MB',
        ],
      ].join(' · '),
      style: Theme.of(context).textTheme.bodySmall,
    );
  }
}
