import 'dart:math' as math;

import 'package:material_ui/material_ui.dart';

import '../storage/files_page.dart';
import '../storage/test_data.dart';
import '../storage/transcript_compare.dart';
import 'voice_engine.dart';

class VoicePage extends StatefulWidget {
  const VoicePage({super.key});

  @override
  State<VoicePage> createState() => _VoicePageState();
}

class _VoicePageState extends State<VoicePage> {
  final VoiceEngine _engine = VoiceEngine();

  @override
  void dispose() {
    _engine.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      // Bàn phím (hộp thoại nhập tên) không làm co trang; hộp thoại tự né bàn phím.
      resizeToAvoidBottomInset: false,
      appBar: AppBar(
        title: const Text('Tách giọng của tôi'),
        actions: [
          IconButton(
            tooltip: 'Tệp âm thanh đã lưu',
            icon: const Icon(Icons.folder_open),
            onPressed: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => FilesPage(engine: _engine),
              ),
            ),
          ),
        ],
      ),
      body: SafeArea(
        child: ListenableBuilder(
          listenable: _engine,
          builder: (context, _) {
            final result = _engine.result;
            // Cột không lười (không gỡ mục khuất màn hình), tránh lỗi gỡ widget khi màn hình đổi cỡ.
            return SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (_engine.error case final message?) _ErrorBanner(message),
                  if (_engine.warning case final message?)
                    _WarningBanner(message),
                  _ProfilesSection(_engine),
                  const Divider(height: 40),
                  _TakeSection(_engine),
                  if (result != null) ...[
                    const Divider(height: 40),
                    _ResultSection(_engine, result),
                  ],
                  const Divider(height: 40),
                  _SessionsSection(_engine),
                ],
              ),
            );
          },
        ),
      ),
    );
  }
}

class _ErrorBanner extends StatelessWidget {
  const _ErrorBanner(this.message);

  final String message;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Container(
      margin: const EdgeInsets.only(bottom: 16),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: colors.errorContainer,
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(message, style: TextStyle(color: colors.onErrorContainer)),
    );
  }
}

class _Heading extends StatelessWidget {
  const _Heading(this.title, this.description);

  final String title;
  final String description;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title, style: theme.textTheme.titleLarge),
          const SizedBox(height: 4),
          Text(
            description,
            style: theme.textTheme.bodyMedium?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
        ],
      ),
    );
  }
}

/// Hộp thoại hỏi tên người đăng ký. Tự giữ ô nhập để không bị hủy khi hộp thoại còn đang đóng.
class _EnrollDialog extends StatefulWidget {
  const _EnrollDialog({required this.initial});

  final String initial;

  @override
  State<_EnrollDialog> createState() => _EnrollDialogState();
}

class _EnrollDialogState extends State<_EnrollDialog> {
  late final _controller = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Đăng ký mẫu giọng mới'),
      content: TextField(
        controller: _controller,
        autofocus: true,
        decoration: const InputDecoration(
          labelText: 'Giọng của ai?',
          helperText: 'Người này tự nói vào micro, người khác giữ im lặng.',
          helperMaxLines: 2,
        ),
        onSubmitted: (v) => Navigator.pop(context, v),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(context, _controller.text),
          child: const Text('Bắt đầu nói'),
        ),
      ],
    );
  }
}

/// Các mẫu giọng đã đăng ký: chọn người cần tách, thêm mẫu mới, xóa mẫu.
class _ProfilesSection extends StatelessWidget {
  const _ProfilesSection(this.engine);

  final VoiceEngine engine;

  Future<void> _enroll(BuildContext context) async {
    final name = await showDialog<String>(
      context: context,
      builder: (_) =>
          _EnrollDialog(initial: engine.selectedProfile?.name ?? 'Tôi'),
    );
    if (name != null && name.trim().isNotEmpty)
      await engine.startEnroll(name.trim());
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final enrolling = engine.state == EngineState.enrolling;
    final selected = engine.selectedProfile;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _Heading(
          'Mẫu giọng',
          selected == null
              ? 'Chưa có mẫu nào. Mỗi người tự nói tự nhiên ${VoiceEngine.enrollSeconds} giây ở chỗ yên tĩnh.'
              : 'Đang tách giọng của ${selected.name} (${selected.label}). '
                    'Chọn mẫu khác để tách người khác. Mẫu chỉ lưu trên điện thoại này.',
        ),
        if (enrolling) ...[
          _LevelMeter(
            level: engine.level,
            label:
                'Đang nghe, còn ${math.max(0, VoiceEngine.enrollSeconds - engine.elapsed)} giây',
          ),
          const SizedBox(height: 12),
          OutlinedButton(
            onPressed: engine.finishEnroll,
            child: const Text('Xong sớm'),
          ),
        ] else ...[
          RadioGroup<String>(
            groupValue: engine.selectedProfileId,
            onChanged: (id) {
              if (id != null && !engine.busy) engine.selectProfile(id);
            },
            child: Column(
              children: [
                for (final p in engine.profiles) _profileTile(p, theme),
              ],
            ),
          ),
          const SizedBox(height: 8),
          FilledButton.tonalIcon(
            onPressed: engine.busy ? null : () => _enroll(context),
            icon: const Icon(Icons.mic),
            label: const Text('Đăng ký mẫu mới'),
          ),
        ],
      ],
    );
  }

  Widget _profileTile(VoiceProfile p, ThemeData theme) => RadioListTile<String>(
    contentPadding: EdgeInsets.zero,
    value: p.id,
    enabled: !engine.busy,
    title: Text(p.title),
    subtitle: Text(
      [
        _date(p.createdAt),
        if (p.seconds > 0) '${p.seconds.toStringAsFixed(0)} giây có tiếng',
        p.highPass ? 'có lọc thông cao 80 Hz' : 'không lọc',
        if (p.similarityToSelected case final s?)
          'giống mẫu đang chọn ${s.toStringAsFixed(2)}',
      ].join(' · '),
      style: p.similarityToSelected != null && p.similarityToSelected! >= 0.6
          ? TextStyle(color: theme.colorScheme.error)
          : null,
    ),
    secondary: Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        // Nghe lại bản ghi lúc đăng ký (mẫu chuyển từ bản cũ không có bản ghi).
        if (p.audioPath case final path?)
          IconButton(
            tooltip: engine.playingFile == path
                ? 'Dừng nghe'
                : 'Nghe bản đăng ký của ${p.title}',
            icon: Icon(
              engine.playingFile == path
                  ? Icons.stop_circle_outlined
                  : Icons.play_circle_outline,
            ),
            onPressed: engine.busy ? null : () => engine.toggleFile(path),
          ),
        IconButton(
          tooltip: 'Xóa mẫu ${p.title}',
          icon: const Icon(Icons.delete_outline),
          onPressed: engine.busy ? null : () => engine.deleteProfile(p.id),
        ),
      ],
    ),
  );
}

String _date(DateTime t) =>
    '${t.day.toString().padLeft(2, '0')}/${t.month.toString().padLeft(2, '0')} '
    '${t.hour.toString().padLeft(2, '0')}:${t.minute.toString().padLeft(2, '0')}';

/// Các phiên test đã lưu: mở lại để nghe, chạy lại với mẫu đang chọn, hoặc xóa.
class _SessionsSection extends StatelessWidget {
  const _SessionsSection(this.engine);

  final VoiceEngine engine;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final selected = engine.selectedProfile;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _Heading(
          'Phiên test đã lưu',
          'Mỗi lần tách đều được lưu bản gốc, bản đã tách và thông số'
              '${engine.testDataDir == null ? '' : ' tại ${engine.testDataDir}'}.',
        ),
        if (engine.sessions.isEmpty) const Text('Chưa có phiên nào.'),
        for (final s in engine.sessions.take(30))
          ListTile(
            contentPadding: EdgeInsets.zero,
            leading: Icon(
              s.mismatch ? Icons.warning_amber : Icons.graphic_eq,
              color: s.mismatch ? theme.colorScheme.error : null,
            ),
            // Ngày giờ luôn đứng đầu; nhãn tự đặt (nếu có) thay cho tên người đăng ký.
            title: Text(
              '${_date(s.createdAt)} · ${s.name ?? '${s.profileName ?? '?'} ${s.profileLabel ?? ''}'}',
            ),
            subtitle: Text(
              [
                if (s.name != null)
                  '${s.profileName ?? '?'} ${s.profileLabel ?? ''}',
                s.sourceLabel,
                s.model,
                '${s.seconds.toStringAsFixed(1)} s',
                if (s.similarityAfter case final v?)
                  'giống ${v.toStringAsFixed(2)}',
                if (s.sdrAfter case final v?)
                  'SI-SDR ${v.toStringAsFixed(1)} dB',
                if (s.filtersLabel.isNotEmpty) s.filtersLabel,
                if (s.hasAnswer) 'có đáp án',
                if (s.mismatch) 'giống người khác hơn',
              ].join(' · '),
            ),
            onTap: engine.busy ? null : () => engine.openSession(s.id),
            trailing: PopupMenuButton<String>(
              tooltip: 'Thao tác với phiên',
              enabled: !engine.busy,
              onSelected: (action) => switch (action) {
                'replay' => engine.replaySession(s.id),
                'rename' => _rename(context, engine, s),
                'answer' => _editAnswer(context, engine, s),
                _ => engine.deleteSession(s.id),
              },
              itemBuilder: (_) => [
                PopupMenuItem(
                  value: 'replay',
                  enabled: selected != null,
                  child: Text(
                    'Tách lại với mẫu ${selected?.title ?? '(chưa chọn)'}',
                  ),
                ),
                const PopupMenuItem(value: 'rename', child: Text('Đổi tên')),
                PopupMenuItem(
                  value: 'answer',
                  child: Text(s.hasAnswer ? 'Sửa đáp án' : 'Thêm đáp án'),
                ),
                const PopupMenuItem(value: 'delete', child: Text('Xóa phiên')),
              ],
            ),
          ),
      ],
    );
  }
}

class _WarningBanner extends StatelessWidget {
  const _WarningBanner(this.message);

  final String message;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Container(
      margin: const EdgeInsets.only(bottom: 16),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: colors.tertiaryContainer,
        borderRadius: BorderRadius.circular(8),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(Icons.warning_amber, color: colors.onTertiaryContainer),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              message,
              style: TextStyle(color: colors.onTertiaryContainer),
            ),
          ),
        ],
      ),
    );
  }
}

class _TakeSection extends StatelessWidget {
  const _TakeSection(this.engine);

  final VoiceEngine engine;

  @override
  Widget build(BuildContext context) {
    final recording = engine.state == EngineState.recording;
    final demo = engine.state == EngineState.demo;
    final processing = engine.state == EngineState.processing;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const _Heading(
          'Thử trong chỗ ồn',
          'Để người khác nói cùng lúc với bạn, rồi nghe xem app có giữ lại đúng giọng bạn không.',
        ),
        SegmentedButton<SeparatorModel>(
          segments: const [
            ButtonSegment(
              value: SeparatorModel.int8,
              label: Text('Nhanh (int8)'),
            ),
            ButtonSegment(
              value: SeparatorModel.fp32,
              label: Text('Gốc (fp32)'),
            ),
          ],
          selected: {engine.model},
          onSelectionChanged: engine.busy
              ? null
              : (s) => engine.selectModel(s.single),
        ),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Nghe trực tiếp'),
          subtitle: const Text(
            'Khi thu bằng micro, cần đeo tai nghe để tiếng không dội lại.',
          ),
          value: engine.listenLive,
          onChanged: engine.busy ? null : (v) => engine.setListenLive(value: v),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('Lọc thông cao 80 Hz'),
          subtitle: const Text(
            'Giảm tiếng gió, tiếng ù trước khi tách. Áp dụng cả lúc đăng ký giọng: '
            'bật/tắt xong nên đăng ký lại mẫu.',
          ),
          value: engine.highPass,
          onChanged: engine.busy ? null : (v) => engine.setFilters(highPass: v),
        ),
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          controlAffinity: ListTileControlAffinity.leading,
          title: const Text('RNNoise sau khi tách'),
          subtitle: const Text(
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
          subtitle: const Text(
            'Theo từng câu: bỏ câu mà tách giọng đã gần như xóa hết; nghi ngờ và câu đủ dài thì so giọng bằng ECAPA. '
            'Kết quả từng câu hiện ở phần Kết quả.',
          ),
          value: engine.leakGate,
          onChanged: engine.busy ? null : (v) => engine.setLeakGate(v ?? true),
        ),
        Text(
          'Các bộ lọc này dùng cho cả tab Trò chuyện.',
          style: Theme.of(context).textTheme.bodySmall,
        ),
        const SizedBox(height: 8),
        if (recording || demo) ...[
          _LiveSection(
            engine,
            title: demo ? 'Đang chạy mẫu' : 'Đang thu, ${engine.elapsed} giây',
          ),
          const SizedBox(height: 12),
        ],
        if (recording) ...[
          FilledButton.icon(
            onPressed: engine.finishTake,
            icon: const Icon(Icons.stop),
            label: const Text('Dừng và xem kết quả'),
          ),
        ] else if (processing) ...[
          const LinearProgressIndicator(),
          const SizedBox(height: 12),
          const Text('Đang xử lý…', textAlign: TextAlign.center),
        ] else if (!demo) ...[
          FilledButton.icon(
            onPressed: engine.enrolled && !engine.busy
                ? engine.startTake
                : null,
            icon: const Icon(Icons.fiber_manual_record),
            label: Text(
              engine.selectedProfile == null
                  ? 'Đăng ký hoặc chọn mẫu giọng trước đã'
                  : 'Bắt đầu thu (tách giọng ${engine.selectedProfile!.name})',
            ),
          ),
          const SizedBox(height: 20),
          const Text(
            'Mẫu dựng sẵn: giọng nam và giọng nữ nói cùng lúc. Chọn người cần tách:',
          ),
          const SizedBox(height: 8),
          SegmentedButton<String>(
            segments: const [
              ButtonSegment(value: 'male', label: Text('Giọng nam')),
              ButtonSegment(value: 'female', label: Text('Giọng nữ')),
            ],
            selected: {engine.demoVoice},
            onSelectionChanged: engine.busy
                ? null
                : (s) => engine.setDemoVoice(s.single),
          ),
          TextButton(
            onPressed: engine.busy ? null : engine.runDemo,
            child: const Text('Chạy mẫu dựng sẵn'),
          ),
        ],
      ],
    );
  }
}

/// Bản gốc và bản đã tách, chạy ngay trong lúc thu.
class _LiveSection extends StatelessWidget {
  const _LiveSection(this.engine, {required this.title});

  final VoiceEngine engine;
  final String title;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final live = engine.live;
    final delay = live.delayMs;
    final peak = [...live.original, ...live.separated].fold(0.02, math.max);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text(title),
        const SizedBox(height: 8),
        for (final separated in [false, true]) ...[
          _Waveform(
            label: separated ? 'Đã tách, trực tiếp' : 'Micro nghe thấy',
            samples: separated ? live.separated : live.original,
            peak: peak,
            position: 0,
            active: separated,
            color: separated ? colors.primary : colors.outline,
          ),
          const SizedBox(height: 8),
        ],
        Text(
          [
            if (delay != null) 'Trễ $delay ms',
            if (live.audible) 'đang phát trực tiếp' else 'không phát ra tiếng',
          ].join(', '),
        ),
      ],
    );
  }
}

class _ResultSection extends StatelessWidget {
  const _ResultSection(this.engine, this.result);

  final VoiceEngine engine;
  final SeparationResult result;

  static String _percent(double v) => '${(v.clamp(0, 1) * 100).round()}%';
  static String _db(double v) => '${v.toStringAsFixed(1)} dB';

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final separated = engine.listeningToSeparated;
    final before = result.similarityBefore, after = result.similarityAfter;
    final sdrBefore = result.sdrBefore, sdrAfter = result.sdrAfter;
    final realTime = result.realTimeFactor < 1;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _Heading(
          'Kết quả',
          [
            if (result.profileName case final n?)
              'Tách giọng: $n ${result.profileLabel ?? ''}',
            'Đổi qua lại khi đang phát để nghe khác biệt.',
          ].join('. '),
        ),
        for (final isSeparated in [false, true]) ...[
          _Waveform(
            label: isSeparated ? 'Đã tách' : 'Bản thu gốc',
            samples: isSeparated ? result.separatedWave : result.originalWave,
            // Cùng một thang để thấy rõ phần tiếng đã bị loại.
            peak: [
              ...result.originalWave,
              ...result.separatedWave,
            ].fold(0.01, math.max),
            position: engine.position,
            active: separated == isSeparated,
            color: isSeparated ? colors.primary : colors.outline,
            onTap: () => engine.selectTrack(separated: isSeparated),
          ),
          const SizedBox(height: 8),
        ],
        const SizedBox(height: 8),
        Row(
          children: [
            IconButton.filled(
              tooltip: engine.playing ? 'Dừng' : 'Phát',
              onPressed: engine.busy ? null : engine.togglePlayback,
              icon: Icon(engine.playing ? Icons.stop : Icons.play_arrow),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: SegmentedButton<bool>(
                segments: const [
                  ButtonSegment(value: false, label: Text('Gốc')),
                  ButtonSegment(value: true, label: Text('Đã tách')),
                ],
                selected: {separated},
                onSelectionChanged: (s) =>
                    engine.selectTrack(separated: s.single),
              ),
            ),
          ],
        ),
        const SizedBox(height: 20),
        _Metric(
          'Độ giống giọng đã đăng ký',
          before == null || after == null
              ? 'Không đủ tiếng nói để đo'
              : '${_percent(before)} → ${_percent(after)}',
        ),
        if (sdrBefore != null && sdrAfter != null)
          _Metric(
            'Độ sạch so với bản gốc (SI-SDR)',
            '${_db(sdrBefore)} → ${_db(sdrAfter)}',
          ),
        _UtteranceList(engine, result),
        _AnswerBlock(engine, result),
        _Metric(
          'Tốc độ xử lý',
          realTime
              ? 'Nhanh gấp ${(1 / result.realTimeFactor).toStringAsFixed(1)} lần thời gian thực'
              : 'Chậm hơn thời gian thực ${result.realTimeFactor.toStringAsFixed(1)} lần',
        ),
        _Metric(
          'Bộ lọc',
          [
            result.highPass ? 'Thông cao 80 Hz: bật' : 'Thông cao 80 Hz: tắt',
            result.leakGate ? 'Lọc tiếng lọt: bật' : 'Lọc tiếng lọt: tắt',
            if (result.rnnoise)
              'RNNoise: bật${result.denoiseRtf == null ? '' : ', tốn ${(result.denoiseRtf! * 100).toStringAsFixed(1)}% thời gian thực'}'
            else
              'RNNoise: tắt',
          ].join('\n'),
        ),
        if (result.matches.isNotEmpty)
          _Metric(
            'Kết quả giống mẫu nào (cao nhất trước)',
            [
              for (final m in result.matches.take(4))
                '${m.name} ${m.label}: ${m.similarity.toStringAsFixed(2)}',
            ].join('\n'),
          ),
        if (result.mismatch)
          Text(
            'Kết quả giống người khác hơn người đã chọn: model có thể đang tách nhầm người.',
            style: TextStyle(color: colors.error),
          ),
        _Metric('Độ trễ của thuật toán', '${result.latencyMs} ms'),
        if (result.liveDelayMs case final delay?)
          _Metric('Độ trễ khi chạy trực tiếp', '$delay ms'),
      ],
    );
  }
}

class _Metric extends StatelessWidget {
  const _Metric(this.label, this.value);

  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: theme.textTheme.bodySmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
          Text(value, style: theme.textTheme.titleMedium),
        ],
      ),
    );
  }
}

class _LevelMeter extends StatelessWidget {
  const _LevelMeter({required this.level, required this.label});

  final double level;
  final String label;

  @override
  Widget build(BuildContext context) {
    // Đổi RMS sang dB để tiếng nhỏ vẫn làm thanh nhúc nhích.
    final db = 20 * math.log(math.max(level, 1e-4)) / math.ln10;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(label),
        const SizedBox(height: 8),
        LinearProgressIndicator(
          value: ((db + 65) / 55).clamp(0.0, 1.0),
          minHeight: 10,
          borderRadius: BorderRadius.circular(5),
        ),
      ],
    );
  }
}

class _Waveform extends StatelessWidget {
  const _Waveform({
    required this.label,
    required this.samples,
    required this.peak,
    required this.position,
    required this.active,
    required this.color,
    this.onTap,
  });

  final String label;
  final List<double> samples;
  final double peak;
  final double position;
  final bool active;
  final Color color;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Semantics(
      button: onTap != null,
      selected: active,
      label: 'Dạng sóng $label',
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(8),
        child: Ink(
          padding: const EdgeInsets.all(12),
          decoration: BoxDecoration(
            color: colors.surfaceContainer,
            borderRadius: BorderRadius.circular(8),
            border: Border.all(
              color: active ? colors.primary : colors.surfaceContainer,
              width: 2,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              ExcludeSemantics(
                child: Text(
                  label,
                  style: Theme.of(context).textTheme.labelLarge,
                ),
              ),
              const SizedBox(height: 8),
              SizedBox(
                height: 64,
                width: double.infinity,
                child: CustomPaint(
                  painter: _WavePainter(
                    samples: samples,
                    peak: peak,
                    position: active ? position : 0,
                    color: color,
                    cursor: colors.onSurface,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _WavePainter extends CustomPainter {
  const _WavePainter({
    required this.samples,
    required this.peak,
    required this.position,
    required this.color,
    required this.cursor,
  });

  final List<double> samples;
  final double peak;
  final double position;
  final Color color;
  final Color cursor;

  @override
  void paint(Canvas canvas, Size size) {
    final step = size.width / samples.length;
    final bar = Paint()
      ..color = color
      ..strokeWidth = step * 0.6
      ..strokeCap = StrokeCap.round;
    final middle = size.height / 2;
    for (var i = 0; i < samples.length; i++) {
      final x = (i + 0.5) * step;
      final half = math.max(0.5, samples[i] / peak * middle);
      canvas.drawLine(Offset(x, middle - half), Offset(x, middle + half), bar);
    }
    if (position > 0) {
      final x = position * size.width;
      canvas.drawLine(
        Offset(x, 0),
        Offset(x, size.height),
        Paint()
          ..color = cursor
          ..strokeWidth = 2,
      );
    }
  }

  @override
  bool shouldRepaint(_WavePainter old) =>
      old.samples != samples || old.position != position || old.color != color;
}

/// Từng câu VAD chốt trong bản đã tách: giữ hay bỏ (lọc tiếng lọt), số liệu, chữ STT, nghe riêng.
/// Chạy giống hệt chuỗi của Trò chuyện để tự kiểm tra âm thanh và chữ có đúng không.
class _UtteranceList extends StatelessWidget {
  const _UtteranceList(this.engine, this.result);

  final VoiceEngine engine;
  final SeparationResult result;

  static String _sec(int ms) => (ms / 1000).toStringAsFixed(1);

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final list = result.utterances;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(
            'Từng câu (VAD → lọc tiếng lọt → STT trên máy)',
            style: theme.textTheme.bodySmall?.copyWith(
              color: colors.onSurfaceVariant,
            ),
          ),
          if (list.isEmpty)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 6),
              child: Text(
                'Không có câu nào được VAD chốt (hoặc phiên cũ chưa có phân tích).',
              ),
            ),
          for (final u in list)
            Card(
              margin: const EdgeInsets.symmetric(vertical: 4),
              child: Padding(
                padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            children: [
                              Text(
                                '${_sec(u.startMs)}–${_sec(u.endMs)} s',
                                style: theme.textTheme.labelLarge,
                              ),
                              const SizedBox(width: 8),
                              Text(
                                u.kept ? 'GỬI STT' : 'BỎ',
                                style: theme.textTheme.labelLarge?.copyWith(
                                  color: u.kept ? colors.primary : colors.error,
                                  fontWeight: FontWeight.bold,
                                ),
                              ),
                            ],
                          ),
                          Text(
                            [
                              u.reason,
                              if (u.ratioDb case final r?)
                                'tỉ lệ ${r.toStringAsFixed(1)} dB',
                              if (u.peakPostDb case final p?)
                                'đỉnh ${p.toStringAsFixed(1)} dBFS',
                              if (u.similarity case final s?)
                                'ECAPA ${s.toStringAsFixed(2)} (${u.ecapaMs} ms)',
                            ].join(' · '),
                            style: theme.textTheme.bodySmall,
                          ),
                          const SizedBox(height: 4),
                          Text(
                            u.text.isEmpty ? '(STT không ra chữ)' : u.text,
                            style: theme.textTheme.bodyLarge?.copyWith(
                              decoration: u.kept
                                  ? null
                                  : TextDecoration.lineThrough,
                              color: u.kept ? null : colors.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    IconButton(
                      tooltip:
                          'Nghe riêng câu ${_sec(u.startMs)}–${_sec(u.endMs)} s',
                      icon: Icon(
                        engine.clipPath != null &&
                                engine.playingFile == engine.clipPath &&
                                engine.clipPath!.contains(
                                  'clip_${u.from}_${u.to}.wav',
                                )
                            ? Icons.stop_circle_outlined
                            : Icons.play_circle_outline,
                      ),
                      onPressed: engine.busy
                          ? null
                          : () => engine.toggleClip(u),
                    ),
                  ],
                ),
              ),
            ),
        ],
      ),
    );
  }
}

Future<void> _rename(
  BuildContext context,
  VoiceEngine engine,
  SavedSession s,
) async {
  final name = await showDialog<String>(
    context: context,
    builder: (_) =>
        _RenameDialog(initial: s.name ?? '', time: _date(s.createdAt)),
  );
  if (name != null) await engine.renameSession(s.id, name);
}

/// Thêm hoặc sửa đáp án của một phiên đã lưu mà không cần mở phiên đó.
Future<void> _editAnswer(
  BuildContext context,
  VoiceEngine engine,
  SavedSession s,
) async {
  final text = await showDialog<String>(
    context: context,
    builder: (_) => _AnswerDialog(initial: s.answer ?? ''),
  );
  if (text != null) await engine.setAnswer(s.id, text);
}

/// Hộp thoại đặt tên phiên; tự giữ ô nhập để không bị hủy khi hộp thoại đang đóng.
class _RenameDialog extends StatefulWidget {
  const _RenameDialog({required this.initial, required this.time});

  final String initial;

  /// Ngày giờ của phiên: luôn giữ nguyên, chỉ nhãn phía sau là sửa được.
  final String time;

  @override
  State<_RenameDialog> createState() => _RenameDialogState();
}

class _RenameDialogState extends State<_RenameDialog> {
  late final _controller = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Đổi tên phiên'),
      content: TextField(
        controller: _controller,
        autofocus: true,
        decoration: InputDecoration(
          labelText: 'Nhãn đánh dấu',
          prefixText: '${widget.time} · ',
          helperText: 'Ngày giờ luôn giữ nguyên. Để trống thì hiện tên người đăng ký như cũ.',
          helperMaxLines: 2,
        ),
        onSubmitted: (v) => Navigator.pop(context, v),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(context, _controller.text),
          child: const Text('Lưu'),
        ),
      ],
    );
  }
}

/// Đáp án (chữ đúng người dùng đã nói) và so sánh với chữ STT: WER, CER, chỗ sai.
/// Đáp án lưu cùng phiên và đi theo sang phiên tách lại, để so tiếp sau mỗi lần chỉnh.
class _AnswerBlock extends StatelessWidget {
  const _AnswerBlock(this.engine, this.result);

  final VoiceEngine engine;
  final SeparationResult result;

  Future<void> _edit(BuildContext context) async {
    final text = await showDialog<String>(
      context: context,
      builder: (_) => _AnswerDialog(initial: result.answer ?? ''),
    );
    if (text != null) await engine.setAnswer(result.sessionId!, text);
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final answer = result.answer;
    final kept = result.utterances
        .where((u) => u.kept)
        .map((u) => u.text)
        .join(' ');
    final all = result.utterances.map((u) => u.text).join(' ');
    final keptScore = answer == null ? null : compareTranscript(answer, kept);
    final allScore = answer == null || kept == all
        ? null
        : compareTranscript(answer, all);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  'Đáp án (chữ đúng bạn đã nói)',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ),
              TextButton.icon(
                icon: Icon(
                  answer == null ? Icons.add : Icons.edit_outlined,
                  size: 18,
                ),
                label: Text(answer == null ? 'Thêm đáp án' : 'Sửa đáp án'),
                onPressed: engine.busy || result.sessionId == null
                    ? null
                    : () => _edit(context),
              ),
            ],
          ),
          if (answer == null)
            Text(
              result.sessionId == null
                  ? 'Phiên này chưa được lưu nên không thêm đáp án được.'
                  : 'Chưa có đáp án. Thêm đáp án để so với chữ STT; khi tách lại phiên này, đáp án đi theo.',
              style: theme.textTheme.bodySmall,
            )
          else ...[
            Text(answer, style: theme.textTheme.bodyLarge),
            if (result.utterances.isEmpty)
              const Padding(
                padding: EdgeInsets.only(top: 6),
                child: Text(
                  'Phiên này chưa có chữ STT để so. Hãy tách lại phiên để có phân tích từng câu.',
                ),
              ),
            if (keptScore != null)
              _ScoreView('Chữ gửi STT (sau lọc tiếng lọt)', keptScore),
            if (allScore != null)
              _ScoreView('Chữ STT của mọi câu (kể cả câu bị bỏ)', allScore),
          ],
        ],
      ),
    );
  }
}

class _ScoreView extends StatelessWidget {
  const _ScoreView(this.title, this.score);

  final String title;
  final TranscriptScore score;

  static String _pct(double v) => '${(v * 100).toStringAsFixed(1)}%';

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final missing = [
      for (final t in score.tokens)
        if (t.kind == DiffKind.deleted) t.reference!,
    ];
    return Card(
      margin: const EdgeInsets.only(top: 8),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(title, style: theme.textTheme.labelLarge),
            const SizedBox(height: 4),
            Text(
              'WER ${_pct(score.wer)} · CER ${_pct(score.cer)} · '
              '${score.substitutions} từ sai, ${score.deletions} từ thiếu, ${score.insertions} từ thừa '
              '(đáp án ${score.referenceWords} từ)',
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 6),
            // Chữ STT: từ đúng để bình thường, từ sai gạch dưới màu lỗi, từ thừa gạch ngang.
            Text.rich(
              TextSpan(
                children: [
                  for (final t in score.tokens)
                    if (t.kind != DiffKind.deleted)
                      TextSpan(
                        text: '${t.hypothesis} ',
                        style: switch (t.kind) {
                          DiffKind.substituted => TextStyle(
                            color: colors.error,
                            decoration: TextDecoration.underline,
                            fontWeight: FontWeight.bold,
                          ),
                          DiffKind.inserted => TextStyle(
                            color: colors.error,
                            decoration: TextDecoration.lineThrough,
                          ),
                          _ => null,
                        },
                      ),
                ],
              ),
              style: theme.textTheme.bodyLarge,
            ),
            if (score.tokens.any((t) => t.kind == DiffKind.substituted))
              Text(
                'Sai: ${[for (final t in score.tokens)
                  if (t.kind == DiffKind.substituted) '"${t.hypothesis}" → đúng là "${t.reference}"'].join(', ')}',
                style: theme.textTheme.bodySmall?.copyWith(color: colors.error),
              ),
            if (missing.isNotEmpty)
              Text(
                'Thiếu: ${missing.join(', ')}',
                style: theme.textTheme.bodySmall?.copyWith(color: colors.error),
              ),
          ],
        ),
      ),
    );
  }
}

/// Hộp thoại nhập đáp án; tự giữ ô nhập để không bị hủy khi hộp thoại đang đóng.
class _AnswerDialog extends StatefulWidget {
  const _AnswerDialog({required this.initial});

  final String initial;

  @override
  State<_AnswerDialog> createState() => _AnswerDialogState();
}

class _AnswerDialogState extends State<_AnswerDialog> {
  late final _controller = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Đáp án của phiên'),
      content: TextField(
        controller: _controller,
        autofocus: true,
        minLines: 3,
        maxLines: 8,
        decoration: const InputDecoration(
          labelText: 'Chữ đúng bạn đã nói',
          helperText: 'So với chữ STT, không phân biệt hoa thường và dấu câu. Để trống thì xóa đáp án.',
          helperMaxLines: 2,
          border: OutlineInputBorder(),
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(context, _controller.text),
          child: const Text('Lưu'),
        ),
      ],
    );
  }
}
