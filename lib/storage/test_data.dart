/// Dữ liệu test lưu trên máy: các mẫu giọng đã đăng ký và các phiên tách âm.
library;

double? _num(Object? v) => (v as num?)?.toDouble();

/// Một mẫu giọng đã đăng ký (mỗi người có thể có nhiều mẫu: enroll_1, enroll_2...).
class VoiceProfile {
  VoiceProfile.fromMap(Map<Object?, Object?> m)
    : id = m['id']! as String,
      name = m['name']! as String,
      label = m['label']! as String,
      createdAt = DateTime.fromMillisecondsSinceEpoch(
        (m['createdAt']! as num).toInt(),
      ),
      seconds = _num(m['seconds']) ?? 0,
      source = m['source'] as String? ?? 'mic',
      similarityToSelected = _num(m['similarityToSelected']),
      audioPath = m['audioPath'] as String?,
      enrollLabel = m['enrollLabel'] as String?,
      highPass = m['highPass'] as bool? ?? false;

  final String id;
  final String name;
  final String label;
  final DateTime createdAt;

  /// Số giây có tiếng nói trong bản đăng ký.
  final double seconds;
  final String source;

  /// Giống mẫu đang chọn tới đâu (cosine); null với chính mẫu đang chọn.
  final double? similarityToSelected;

  /// Bản ghi âm lúc đăng ký; null với mẫu chuyển từ phiên bản cũ.
  final String? audioPath;

  /// Lúc đăng ký có lọc thông cao 80 Hz không (mẫu tạo trước khi có bộ lọc là không).
  final bool highPass;

  /// Các bước xử lý lúc đăng ký; null với mẫu tạo trước khi có phần này.
  final String? enrollLabel;

  String get title => '$name · $label';
}

/// Khuếch đại trước REAL-TSE và limiter đã dùng trong một lần tách (khóa "inputGain" trong meta).
/// Phiên cũ không có khóa này thì [tryParse] trả null: coi như không khuếch đại, không limiter.
class InputGainInfo {
  InputGainInfo.fromMap(Map<Object?, Object?> m)
    : on = m['on'] as bool? ?? false,
      db = (m['db'] as num? ?? 0).toInt(),
      limiter = m['limiter'] as bool? ?? false,
      restore = m['restore'] as bool? ?? true,
      appliedDb = (m['appliedDb'] as num?)?.toInt(),
      limitedPercent = _num(m['limitedPercent']),
      maxReductionDb = _num(m['maxReductionDb']);

  static InputGainInfo? tryParse(Object? v) =>
      v is Map ? InputGainInfo.fromMap(v.cast<Object?, Object?>()) : null;

  final bool on;
  final int db;
  final bool limiter;

  /// Có chia lại mức sau REAL-TSE không. Phiên ghi trước khi có ô này luôn chia lại (true).
  final bool restore;

  /// Mức thật sự dùng (0 khi tắt khuếch đại); null với phiên chỉ lưu cấu hình.
  final int? appliedDb;
  final double? limitedPercent;
  final double? maxReductionDb;

  String get gainLabel => !on
      ? 'Khuếch đại: tắt'
      : 'Khuếch đại: +$db dB, ${restore ? 'đã trả về mức gốc sau tách' : 'giữ mức đã khuếch đại'}';

  String get limiterLabel {
    if (!limiter) return 'Limiter: tắt';
    final p = limitedPercent, r = maxReductionDb;
    if (p == null || r == null) return 'Limiter: bật';
    if (p == 0) return 'Limiter: bật, không phải giảm lần nào';
    return 'Limiter: bật, giảm tối đa ${r.toStringAsFixed(1)} dB ở ${p.toStringAsFixed(1)}% mẫu';
  }

  /// Nhãn ngắn cho danh sách phiên.
  String get shortLabel =>
      [if (on) '+$db dB', if (limiter) 'limiter'].join(' + ');
}

/// Kết quả tách giống một mẫu giọng tới đâu.
class SpeakerMatch {
  SpeakerMatch.fromMap(Map<Object?, Object?> m)
    : id = m['id']! as String,
      name = m['name']! as String,
      label = m['label']! as String,
      similarity = _num(m['similarity'])!;

  final String id;
  final String name;
  final String label;
  final double similarity;
}

/// Một phiên tách âm đã lưu (raw.wav, separated.wav, meta.json).
class SavedSession {
  SavedSession.fromMap(Map<Object?, Object?> m)
    : id = m['id']! as String,
      createdAt = DateTime.fromMillisecondsSinceEpoch(
        (m['createdAt'] as num? ?? 0).toInt(),
      ),
      source = m['source'] as String? ?? '',
      replayOf = m['replayOf'] as String?,
      profileName = m['profileName'] as String?,
      profileLabel = m['profileLabel'] as String?,
      model = m['model'] as String? ?? '',
      seconds = _num(m['seconds']) ?? 0,
      similarityAfter = _num(m['similarityAfter']),
      sdrAfter = _num(m['sdrAfter']),
      mismatch = m['mismatch'] as bool? ?? false,
      highPass = m['highPass'] as bool? ?? false,
      rnnoise = m['rnnoise'] as bool? ?? false,
      inputGain = InputGainInfo.tryParse(m['inputGain']),
      name = m['name'] as String?,
      answer = m['answer'] as String?;

  final String id;
  final DateTime createdAt;

  /// mic, demo-male, demo-female hoặc replay.
  final String source;
  final String? replayOf;
  final String? profileName;
  final String? profileLabel;
  final String model;
  final double seconds;
  final double? similarityAfter;
  final double? sdrAfter;

  /// Kết quả giống người khác hơn người đã chọn.
  final bool mismatch;

  /// Bộ lọc đã dùng trong phiên.
  final bool highPass;
  final bool rnnoise;

  /// Khuếch đại / limiter trước REAL-TSE; null với phiên cũ.
  final InputGainInfo? inputGain;

  /// Tên người dùng tự đặt; null thì hiện theo ngày giờ và người.
  final String? name;

  /// Đáp án để so với chữ STT; null khi chưa có.
  final String? answer;

  bool get hasAnswer => answer != null;

  String get filtersLabel => [
    if (highPass) 'thông cao',
    if (inputGain?.shortLabel case final g? when g.isNotEmpty) g,
    if (rnnoise) 'RNNoise',
  ].join(' + ');

  String get sourceLabel => switch (source) {
    'mic' => 'Thu bằng micro',
    'demo-male' => 'Mẫu dựng sẵn, tách giọng nam',
    'demo-female' => 'Mẫu dựng sẵn, tách giọng nữ',
    'replay' => 'Chạy lại',
    'file' => 'Chạy từ file',
    _ => source,
  };
}

/// Một tệp âm thanh đã lưu (bản ghi đăng ký, bản gốc hoặc bản đã tách của phiên test).
class AudioFile {
  AudioFile.fromMap(Map<Object?, Object?> m)
    : path = m['path']! as String,
      name = m['name']! as String,
      folder = m['folder']! as String,
      kind = m['kind']! as String,
      group = m['group']! as String,
      title = m['title']! as String,
      bytes = (m['bytes']! as num).toInt(),
      seconds = (m['seconds']! as num).toDouble(),
      modified = DateTime.fromMillisecondsSinceEpoch(
        (m['modified']! as num).toInt(),
      ),
      highPass = m['highPass'] as bool? ?? false;

  final String path;
  final String name;
  final String folder;

  /// enroll, raw hoặc separated.
  final String kind;
  final String group;
  final String title;
  final int bytes;
  final double seconds;
  final DateTime modified;

  /// Với bản ghi đăng ký: lúc đó có lọc thông cao 80 Hz không.
  final bool highPass;

  bool get isSession => kind != 'enroll';

  String get size => bytes >= 1 << 20
      ? '${(bytes / (1 << 20)).toStringAsFixed(1)} MB'
      : '${(bytes / 1024).toStringAsFixed(0)} KB';
}

/// Một câu VAD chốt trong bản đã tách, kèm quyết định lọc tiếng lọt và chữ STT (để tự kiểm tra).
class UtteranceCheck {
  UtteranceCheck.fromMap(Map<Object?, Object?> m)
    : from = (m['from']! as num).toInt(),
      to = (m['to']! as num).toInt(),
      startMs = (m['startMs']! as num).toInt(),
      endMs = (m['endMs']! as num).toInt(),
      kept = m['kept'] as bool? ?? true,
      reason = m['reason'] as String? ?? '',
      ratioDb = _num(m['ratioDb']),
      voicedMs = (m['voicedMs'] as num?)?.toInt(),
      peakPostDb = _num(m['peakPostDb']),
      similarity = _num(m['similarity']),
      ecapaMs = (m['ecapaMs'] as num?)?.toInt(),
      text = m['text'] as String? ?? '';

  /// Vị trí mẫu trong bản đã tách (để nghe riêng câu này).
  final int from;
  final int to;
  final int startMs;
  final int endMs;

  /// Có được gửi STT/chatbot trong Trò chuyện không (false = bị coi là tiếng người khác lọt vào).
  final bool kept;
  final String reason;

  /// Trung vị tỉ lệ năng lượng sau/trước tách giọng (dB); null khi tắt lọc.
  final double? ratioDb;
  final int? voicedMs;
  final double? peakPostDb;

  /// Độ giống mẫu giọng (ECAPA), chỉ có khi nghi ngờ và câu đủ dài.
  final double? similarity;
  final int? ecapaMs;
  final String text;
}
