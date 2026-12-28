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

  String get title => '$name · $label';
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
      rnnoise = m['rnnoise'] as bool? ?? false;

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

  String get filtersLabel =>
      [if (highPass) 'thông cao', if (rnnoise) 'RNNoise'].join(' + ');

  String get sourceLabel => switch (source) {
    'mic' => 'Thu bằng micro',
    'demo-male' => 'Mẫu dựng sẵn, tách giọng nam',
    'demo-female' => 'Mẫu dựng sẵn, tách giọng nữ',
    'replay' => 'Chạy lại',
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
