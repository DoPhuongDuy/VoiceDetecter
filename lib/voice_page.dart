import 'dart:math' as math;

import 'package:material_ui/material_ui.dart';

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
      appBar: AppBar(title: const Text('Tách giọng của tôi')),
      body: SafeArea(
        child: ListenableBuilder(
          listenable: _engine,
          builder: (context, _) {
            final result = _engine.result;
            return ListView(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
              children: [
                if (_engine.error case final message?) _ErrorBanner(message),
                _EnrollSection(_engine),
                const Divider(height: 40),
                _TakeSection(_engine),
                if (result != null) ...[
                  const Divider(height: 40),
                  _ResultSection(_engine, result),
                ],
              ],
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

class _EnrollSection extends StatelessWidget {
  const _EnrollSection(this.engine);

  final VoiceEngine engine;

  @override
  Widget build(BuildContext context) {
    final enrolling = engine.state == EngineState.enrolling;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _Heading(
          'Giọng của bạn',
          engine.enrolled && !enrolling
              ? 'Đã đăng ký. Mẫu giọng chỉ lưu trên điện thoại này.'
              : 'Ở nơi yên tĩnh, nói tự nhiên trong ${VoiceEngine.enrollSeconds} giây '
                    'để app nhận ra giọng bạn.',
        ),
        if (enrolling) ...[
          _LevelMeter(
            level: engine.level,
            label: 'Đang nghe, còn ${math.max(0, VoiceEngine.enrollSeconds - engine.elapsed)} giây',
          ),
          const SizedBox(height: 12),
          OutlinedButton(onPressed: engine.finishEnroll, child: const Text('Xong sớm')),
        ] else if (engine.enrolled)
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: engine.busy ? null : engine.startEnroll,
                  icon: const Icon(Icons.mic),
                  label: const Text('Đăng ký lại'),
                ),
              ),
              const SizedBox(width: 12),
              TextButton(
                onPressed: engine.busy ? null : engine.forgetVoice,
                child: const Text('Xóa mẫu giọng'),
              ),
            ],
          )
        else
          FilledButton.icon(
            onPressed: engine.busy ? null : engine.startEnroll,
            icon: const Icon(Icons.mic),
            label: const Text('Đăng ký giọng'),
          ),
      ],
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
            ButtonSegment(value: SeparatorModel.int8, label: Text('Nhanh (int8)')),
            ButtonSegment(value: SeparatorModel.fp32, label: Text('Gốc (fp32)')),
          ],
          selected: {engine.model},
          onSelectionChanged: engine.busy ? null : (s) => engine.selectModel(s.single),
        ),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Nghe trực tiếp'),
          subtitle: const Text('Khi thu bằng micro, cần đeo tai nghe để tiếng không dội lại.'),
          value: engine.listenLive,
          onChanged: engine.busy ? null : (v) => engine.setListenLive(value: v),
        ),
        const SizedBox(height: 8),
        if (recording || demo) ...[
          _LiveSection(engine, title: demo ? 'Đang chạy mẫu' : 'Đang thu, ${engine.elapsed} giây'),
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
            onPressed: engine.enrolled && !engine.busy ? engine.startTake : null,
            icon: const Icon(Icons.fiber_manual_record),
            label: Text(engine.enrolled ? 'Bắt đầu thu' : 'Đăng ký giọng trước đã'),
          ),
          const SizedBox(height: 4),
          TextButton(
            onPressed: engine.busy ? null : engine.runDemo,
            child: const Text('Chạy với mẫu hai người nói có sẵn'),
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
        const _Heading('Kết quả', 'Đổi qua lại khi đang phát để nghe khác biệt.'),
        for (final isSeparated in [false, true]) ...[
          _Waveform(
            label: isSeparated ? 'Đã tách' : 'Bản thu gốc',
            samples: isSeparated ? result.separatedWave : result.originalWave,
            // Cùng một thang để thấy rõ phần tiếng đã bị loại.
            peak: [...result.originalWave, ...result.separatedWave].fold(0.01, math.max),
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
                onSelectionChanged: (s) => engine.selectTrack(separated: s.single),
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
          _Metric('Độ sạch so với bản gốc (SI-SDR)', '${_db(sdrBefore)} → ${_db(sdrAfter)}'),
        _Metric(
          'Tốc độ xử lý',
          realTime
              ? 'Nhanh gấp ${(1 / result.realTimeFactor).toStringAsFixed(1)} lần thời gian thực'
              : 'Chậm hơn thời gian thực ${result.realTimeFactor.toStringAsFixed(1)} lần',
        ),
        _Metric('Độ trễ của thuật toán', '${result.latencyMs} ms'),
        if (result.liveDelayMs case final delay?) _Metric('Độ trễ khi chạy trực tiếp', '$delay ms'),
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
            style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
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
            border: Border.all(color: active ? colors.primary : colors.surfaceContainer, width: 2),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              ExcludeSemantics(child: Text(label, style: Theme.of(context).textTheme.labelLarge)),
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
