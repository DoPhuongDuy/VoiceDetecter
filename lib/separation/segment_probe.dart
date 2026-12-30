import 'package:material_ui/material_ui.dart';

import 'voice_engine.dart';

double? _d(Object? v) => (v as num?)?.toDouble();
int _i(Object? v) => (v as num? ?? 0).toInt();

/// Mẫu giọng gần nhất của một đoạn.
class ProbeMatch {
  ProbeMatch.fromMap(Map<Object?, Object?> m)
    : name = m['name'] as String? ?? '?',
      label = m['label'] as String? ?? '',
      similarity = _d(m['similarity']) ?? 0;

  static ProbeMatch? tryParse(Object? v) =>
      v is Map ? ProbeMatch.fromMap(v.cast<Object?, Object?>()) : null;

  final String name;
  final String label;
  final double similarity;

  String get title => label.isEmpty ? name : '$name · $label';
}

/// Một cửa sổ 2 s của Debug ECAPA theo đoạn (schema version 1, khóa "segmentProbe" trong meta phiên).
class ProbeSegment {
  ProbeSegment.fromMap(Map<Object?, Object?> m)
    : from = _i(m['from']),
      to = _i(m['to']),
      startMs = _i(m['startMs']),
      endMs = _i(m['endMs']),
      tail = m['tail'] as bool? ?? false,
      rawDb = _d(m['rawDb']),
      separatedDb = _d(m['separatedDb']),
      deltaDb = _d(m['deltaDb']),
      rawSimilarity = _d(m['rawSimilarity']),
      separatedSimilarity = _d(m['separatedSimilarity']),
      rawNearest = ProbeMatch.tryParse(m['rawNearest']),
      separatedNearest = ProbeMatch.tryParse(m['separatedNearest']),
      bestOther = ProbeMatch.tryParse(m['bestOther']),
      missing = m['missing'] as String?,
      advisoryCode = (m['advisory'] as Map?)?['code'] as String? ?? '',
      advisoryText = (m['advisory'] as Map?)?['text'] as String? ?? '';

  final int from;
  final int to;
  final int startMs;
  final int endMs;
  final bool tail;
  final double? rawDb;
  final double? separatedDb;
  final double? deltaDb;
  final double? rawSimilarity;
  final double? separatedSimilarity;
  final ProbeMatch? rawNearest;
  final ProbeMatch? separatedNearest;
  final ProbeMatch? bestOther;
  final String? missing;

  /// Nhận định THAM KHẢO (match, other, low, removed, missing); không phải quyết định giữ/bỏ thật.
  final String advisoryCode;
  final String advisoryText;
}

/// Số liệu Debug ECAPA theo đoạn của một phiên. Phiên cũ không có khóa này thì [tryParse] trả null.
class ProbeReport {
  ProbeReport.fromMap(Map<Object?, Object?> m)
    : version = _i(m['version']),
      windowMs = _i(m['windowMs']),
      stepMs = _i(m['stepMs']),
      elapsedMs = _d(m['elapsedMs']),
      embedCalls = _i(m['embedCalls']),
      embedReused = _i(m['embedReused']),
      error = m['error'] as String?,
      segments = [
        for (final s in (m['segments'] as List?) ?? const [])
          if (s is Map) ProbeSegment.fromMap(s.cast<Object?, Object?>()),
      ];

  static ProbeReport? tryParse(Object? v) =>
      v is Map ? ProbeReport.fromMap(v.cast<Object?, Object?>()) : null;

  final int version;
  final int windowMs;
  final int stepMs;
  final double? elapsedMs;
  final int embedCalls;
  final int embedReused;
  final String? error;
  final List<ProbeSegment> segments;
}

/// Bảng Debug ECAPA theo đoạn: mỗi dòng một cửa sổ, bấm để nghe riêng đoạn gốc hoặc đã tách.
class SegmentProbeTable extends StatelessWidget {
  const SegmentProbeTable({
    required this.engine,
    required this.result,
    super.key,
  });

  final VoiceEngine engine;
  final SeparationResult result;

  static String _sec(int ms) => (ms / 1000).toStringAsFixed(1);
  static String _sim(double? v) => v == null ? '–' : v.toStringAsFixed(3);
  static String _db(double? v) => v == null ? '–' : v.toStringAsFixed(1);

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final small = theme.textTheme.bodySmall;
    final colors = theme.colorScheme;
    final report = result.segmentProbe;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('Debug ECAPA theo đoạn', style: theme.textTheme.titleSmall),
          if (report == null)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 6),
              child: Text('Đang phân tích từng đoạn…'),
            )
          else ...[
            Text(
              'Cửa sổ ${_sec(report.windowMs)} s, bước ${_sec(report.stepMs)} s · '
              '${report.segments.length} đoạn · '
              '${report.elapsedMs?.toStringAsFixed(0) ?? '?'} ms · '
              'ECAPA ${report.embedCalls} lần, dùng lại ${report.embedReused}. '
              'Nhận định chỉ để tham khảo, không đổi kết quả tách hay lọc tiếng lọt.',
              style: small,
            ),
            if (report.error case final e?)
              Text('Lỗi: $e', style: TextStyle(color: colors.error)),
            for (final s in report.segments) _row(context, s),
          ],
        ],
      ),
    );
  }

  Widget _row(BuildContext context, ProbeSegment s) {
    final theme = Theme.of(context);
    final small = theme.textTheme.bodySmall;
    final warn = s.advisoryCode == 'other' || s.advisoryCode == 'low';
    Widget play(bool original) {
      final playing = engine.isPlayingClip(s.from, s.to, original: original);
      return IconButton(
        visualDensity: VisualDensity.compact,
        tooltip:
            '${playing ? 'Dừng' : 'Nghe'} đoạn ${original ? 'gốc' : 'đã tách'} '
            '${_sec(s.startMs)}–${_sec(s.endMs)} s',
        icon: Icon(
          playing
              ? Icons.stop_circle_outlined
              : (original ? Icons.mic_none : Icons.graphic_eq),
        ),
        onPressed: engine.busy
            ? null
            : () => engine.toggleRange(s.from, s.to, original: original),
      );
    }

    return Card(
      margin: const EdgeInsets.symmetric(vertical: 3),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 6, 4, 6),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    '${_sec(s.startMs)}–${_sec(s.endMs)} s${s.tail ? ' · đoạn cuối' : ''}',
                    style: theme.textTheme.labelLarge,
                  ),
                  Text(
                    'Giống mẫu chọn: gốc ${_sim(s.rawSimilarity)} → tách ${_sim(s.separatedSimilarity)}',
                  ),
                  if (s.rawNearest case final r?)
                    Text(
                      'Gốc gần nhất: ${r.title} ${_sim(r.similarity)}',
                      style: small,
                    ),
                  if (s.separatedNearest case final n?)
                    Text(
                      'Tách gần nhất: ${n.title} ${_sim(n.similarity)}',
                      style: small,
                    ),
                  if (s.bestOther case final o?)
                    Text(
                      'Mẫu khác cao nhất: ${o.title} ${_sim(o.similarity)}',
                      style: small,
                    ),
                  Text(
                    'Năng lượng ${_db(s.rawDb)} → ${_db(s.separatedDb)} dB, chênh ${_db(s.deltaDb)} dB',
                    style: small,
                  ),
                  if (s.missing case final m?) Text(m, style: small),
                  if (s.advisoryText.isNotEmpty)
                    Text(
                      'Tham khảo: ${s.advisoryText}',
                      style: small?.copyWith(
                        fontStyle: FontStyle.italic,
                        color: warn ? theme.colorScheme.error : null,
                      ),
                    ),
                ],
              ),
            ),
            play(true),
            play(false),
          ],
        ),
      ),
    );
  }
}
