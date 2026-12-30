import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../separation/voice_engine.dart' show voiceEvents, pickAudioFile;
import '../settings/app_settings.dart';

double? _num(Object? v) => (v as num?)?.toDouble();

/// Bốn bộ xử lý của phần đăng ký, theo đúng thứ tự chạy. Riêng với bộ lọc của các tab khác.
class EnrollConfig {
  const EnrollConfig({
    this.highPass = false,
    this.rnnoise = false,
    this.vad = false,
    this.rmsGate = true,
    this.gainDb = 0,
    this.limiter = false,
  });

  EnrollConfig.fromMap(Map<Object?, Object?>? m)
    : highPass = m?['highPass'] as bool? ?? false,
      rnnoise = m?['rnnoise'] as bool? ?? false,
      vad = m?['vad'] as bool? ?? false,
      rmsGate = m?['rmsGate'] as bool? ?? true,
      gainDb = (m?['gainDb'] as num? ?? 0).toInt(),
      limiter = m?['limiter'] as bool? ?? false;

  final bool highPass;
  final bool rnnoise;
  final bool vad;
  final bool rmsGate;

  /// Khuếch đại sau thông cao, trước RNNoise: 0 (tắt) đến 40 dB, mỗi nấc 1 dB.
  final int gainDb;

  /// Limiter chống vỡ tiếng như bên Tách giọng; dùng được cả khi tắt khuếch đại.
  final bool limiter;

  EnrollConfig copyWith({
    bool? highPass,
    bool? rnnoise,
    bool? vad,
    bool? rmsGate,
    int? gainDb,
    bool? limiter,
  }) => EnrollConfig(
    highPass: highPass ?? this.highPass,
    rnnoise: rnnoise ?? this.rnnoise,
    vad: vad ?? this.vad,
    rmsGate: rmsGate ?? this.rmsGate,
    gainDb: gainDb ?? this.gainDb,
    limiter: limiter ?? this.limiter,
  );

  Map<String, Object?> toMap() => {
    'highPass': highPass,
    'rnnoise': rnnoise,
    'vad': vad,
    'rmsGate': rmsGate,
    'gainDb': gainDb,
    'limiter': limiter,
  };

  bool get anyOn =>
      highPass || rnnoise || vad || rmsGate || gainDb > 0 || limiter;

  String get label => anyOn
      ? [
          if (highPass) 'thông cao 80 Hz',
          if (gainDb > 0) 'khuếch đại +$gainDb dB',
          if (limiter) 'limiter',
          if (rnnoise) 'RNNoise',
          if (vad) 'Silero VAD',
          if (rmsGate) 'RMS Gate',
        ].join(' → ')
      : 'không xử lý, dùng nguyên bản thu gốc';

  @override
  bool operator ==(Object other) =>
      other is EnrollConfig && mapEquals(other.toMap(), toMap());

  @override
  int get hashCode =>
      Object.hash(highPass, rnnoise, vad, rmsGate, gainDb, limiter);
}

/// Mức đánh giá do Kotlin tính (ngưỡng nằm ở EnrollLimits).
enum QualityLevel {
  good,
  warn,
  bad,
  unknown;

  static QualityLevel parse(Object? v) =>
      values.byName((v as String? ?? 'unknown').toLowerCase());
}

/// Số đo của bản gốc hoặc bản sau xử lý; null là thiếu dữ liệu.
class EnrollQuality {
  EnrollQuality.fromMap(Map<Object?, Object?> m)
    : seconds = _num(m['seconds'])!,
      speechSeconds = _num(m['speechSeconds'])!,
      speechRatio = _num(m['speechRatio'])!,
      speechLevel = QualityLevel.parse(m['speechLevel']),
      rmsDb = _num(m['rmsDb']),
      speechRmsDb = _num(m['speechRmsDb']),
      peakDb = _num(m['peakDb']),
      clippingPercent = _num(m['clippingPercent']),
      clippingLevel = QualityLevel.parse(m['clippingLevel']),
      windPercent = _num(m['windPercent']),
      windLevel = QualityLevel.parse(m['windLevel']),
      snrDb = _num(m['snrDb']),
      snrLevel = QualityLevel.parse(m['snrLevel']),
      snrNote = m['snrNote'] as String?,
      consistency = _num(m['consistency']),
      consistencyMin = _num(m['consistencyMin']),
      consistencyChunks = (m['consistencyChunks']! as num).toInt(),
      consistencyLevel = QualityLevel.parse(m['consistencyLevel']),
      consistencyNote = m['consistencyNote'] as String?;

  final double seconds;
  final double speechSeconds;
  final double speechRatio;
  final QualityLevel speechLevel;
  final double? rmsDb;
  final double? speechRmsDb;
  final double? peakDb;
  final double? clippingPercent;
  final QualityLevel clippingLevel;
  final double? windPercent;
  final QualityLevel windLevel;
  final double? snrDb;
  final QualityLevel snrLevel;
  final String? snrNote;
  final double? consistency;
  final double? consistencyMin;
  final int consistencyChunks;
  final QualityLevel consistencyLevel;
  final String? consistencyNote;
}

class EnrollAdvice {
  EnrollAdvice.fromMap(Map<Object?, Object?> m)
    : level = QualityLevel.parse(m['level']),
      text = m['text']! as String;

  final QualityLevel level;
  final String text;
}

/// Nhận xét chung về bản thu, rút ra từ số đo gốc và sau xử lý.
class EnrollVerdict {
  EnrollVerdict.fromMap(Map<Object?, Object?> m)
    : level = QualityLevel.parse(m['level']),
      title = m['title']! as String,
      notes = [
        for (final n in m['notes']! as List)
          EnrollAdvice.fromMap(n as Map<Object?, Object?>),
      ];

  final QualityLevel level;
  final String title;
  final List<EnrollAdvice> notes;
}

/// Chữ STT của một nhánh khi chạy Debug.
class DebugBranch {
  DebugBranch.fromMap(Map<Object?, Object?> m)
    : text = m['text']! as String,
      seconds = _num(m['seconds'])!,
      utterances = (m['utterances']! as num).toInt(),
      vadMs = _num(m['vadMs'])!,
      sttMs = _num(m['sttMs'])!;

  static DebugBranch? of(Object? m) =>
      m == null ? null : DebugBranch.fromMap(m as Map<Object?, Object?>);

  final String text;
  final double seconds;
  final int utterances;
  final double vadMs;
  final double sttMs;
}

/// Bản thu đang xem, chưa lưu vào kho mẫu.
class EnrollDraft {
  EnrollDraft.fromMap(Map<Object?, Object?> m)
    : name = m['name']! as String,
      fromSaved = m['basedOn'] != null,
      config = EnrollConfig.fromMap(m['config'] as Map<Object?, Object?>?),
      raw = EnrollQuality.fromMap(m['rawQuality']! as Map<Object?, Object?>),
      processed = EnrollQuality.fromMap(m['quality']! as Map<Object?, Object?>),
      canSave = m['canSave']! as bool,
      blockReason = m['blockReason'] as String?,
      advice = [
        for (final a in m['advice']! as List)
          EnrollAdvice.fromMap(a as Map<Object?, Object?>),
      ],
      verdict = EnrollVerdict.fromMap(m['verdict']! as Map<Object?, Object?>),
      stepMs = {
        for (final e in (m['stepMs']! as Map).entries)
          e.key as String: _num(e.value)!,
      },
      evalMs = _num(m['evalMs'])!,
      embedMs = _num(m['embedMs'])!,
      debugRaw = DebugBranch.of((m['debug'] as Map?)?['raw']),
      debugProcessed = DebugBranch.of((m['debug'] as Map?)?['processed']),
      answer = (m['debug'] as Map?)?['answer'] as String?,
      answerConfirmed = (m['debug'] as Map?)?['confirmed'] as bool? ?? false;

  final String name;

  /// Lấy WAV gốc từ một mẫu đã lưu (không phải vừa thu).
  final bool fromSaved;

  /// Cấu hình đã dùng cho kết quả đang xem.
  final EnrollConfig config;
  final EnrollQuality raw;
  final EnrollQuality processed;
  final bool canSave;
  final String? blockReason;
  final List<EnrollAdvice> advice;
  final EnrollVerdict verdict;
  final Map<String, double> stepMs;
  final double evalMs;
  final double embedMs;
  final DebugBranch? debugRaw;
  final DebugBranch? debugProcessed;
  final String? answer;

  /// false: đáp án lấy tự động từ chữ STT gốc.
  final bool answerConfirmed;
}

/// Thời gian, CPU, RAM của lần xử lý hoặc lần Debug gần nhất.
class EnrollMetrics {
  EnrollMetrics.fromMap(Map<Object?, Object?> m)
    : totalMs = _num(m['totalMs'])!,
      cpuPercent = _num(m['cpuPercent']),
      ramMb = _num(m['ramMb']),
      loadedStt = m['sttLoaded'] as bool? ?? false;

  final double totalMs;
  final double? cpuPercent;
  final double? ramMb;

  /// Lần này có phải nạp model STT không (lần Debug đầu tiên).
  final bool loadedStt;
}

/// Điều khiển màn hình đăng ký. Sống đúng bằng màn hình: đóng màn hình là hủy mọi việc chưa xong.
class EnrollController extends ChangeNotifier {
  EnrollController(this.settings) {
    _events = voiceEvents.listen(_onEvent);
  }

  final AppSettings settings;

  static const _channel = MethodChannel('voice_extractor');
  late final StreamSubscription<Object?> _events;
  bool _closed = false;
  bool _debugging = false;

  /// Cấu hình đang chọn trong Cài đặt; có thể khác cấu hình của kết quả đang xem.
  EnrollConfig get config => settings.enrollConfig;
  EnrollDraft? draft;
  EnrollMetrics? metrics;
  EnrollMetrics? debugMetrics;
  int countdown = 0;
  String? error;

  /// Thông báo không phải lỗi (ví dụ: tệp dài nên chỉ dùng phần đầu).
  String? notice;

  /// Tệp bản nháp đang mở để nghe, theo bản (gốc / sau xử lý).
  String? rawPath;
  String? processedPath;
  bool saved = false;

  bool get configChanged => draft != null && draft!.config != config;

  void _onEvent(Object? event) {
    final e = event! as Map<Object?, Object?>;
    switch (e['type']) {
      case 'enrollCountdown':
        countdown = (e['left']! as num).toInt();
      case 'enrollDraft':
        final m = e['draft']! as Map<Object?, Object?>;
        draft = EnrollDraft.fromMap(m);
        rawPath = null;
        processedPath = null;
        if (m['metrics'] case final Map<Object?, Object?> x) {
          if (_debugging) {
            debugMetrics = EnrollMetrics.fromMap(x);
          } else {
            metrics = EnrollMetrics.fromMap(x);
            debugMetrics = null;
          }
        }
        _debugging = false;
      case 'enrollNotice':
        notice = e['message'] as String?;
      case 'enrollSaved':
        draft = null;
        saved = true;
      case 'error':
        _debugging = false;
        error = e['message'] as String?;
      default:
        return;
    }
    notifyListeners();
  }

  Future<T?> _call<T>(String method, [Map<String, Object?>? args]) async {
    error = null;
    notifyListeners();
    try {
      return await _channel.invokeMethod<T>(method, args);
    } on PlatformException catch (e) {
      if (!_closed) {
        error = e.message ?? e.code;
        notifyListeners();
      }
      return null;
    }
  }

  /// Xin quyền micro, rồi đếm ngược. Đã rời màn hình trong lúc chờ quyền thì không bắt đầu gì cả.
  Future<void> start(String name) async {
    final allowed = await _call<bool>('requestMicrophone') ?? false;
    if (_closed) return;
    if (!allowed) {
      error ??= 'Cần quyền micro để thu âm. Bật quyền này trong phần cài đặt của app.';
      notifyListeners();
      return;
    }
    await _call<void>('startEnroll', {'name': name, 'config': config.toMap()});
  }

  /// Đăng ký từ một file âm thanh chọn trên máy (không cần quyền micro). Hủy chọn thì không làm gì.
  Future<void> startFromFile(String name) async {
    final picked = await pickAudioFile();
    if (_closed || picked == null) return;
    notice = null;
    await _call<void>('enrollFromFile', {
      'name': name,
      'uri': picked.uri,
      'config': config.toMap(),
    });
  }

  Future<void> cancel() => _call<void>('cancelEnroll');

  Future<void> finish() => _call<void>('finishEnroll');

  Future<void> open(String profileId) =>
      _call<void>('openEnrollment', {'id': profileId});

  Future<void> reprocess() =>
      _call<void>('reprocessEnroll', {'config': config.toMap()});

  Future<void> runDebug() {
    _debugging = true;
    return _call<void>('debugEnroll');
  }

  Future<void> setAnswer(String text) =>
      _call<void>('setEnrollAnswer', {'text': text});

  /// Nghe bản gốc / sau xử lý; [playing] là tệp đang phát, bấm lại thì dừng.
  Future<void> togglePlay({
    required bool processed,
    required String? playing,
  }) async {
    final path = processed ? processedPath : rawPath;
    if (path != null && path == playing) {
      await _call<void>('stopFile');
      return;
    }
    final next = await _call<String>('playEnroll', {'processed': processed});
    if (_closed || next == null) return;
    if (processed) {
      processedPath = next;
    } else {
      rawPath = next;
    }
    notifyListeners();
  }

  Future<void> save() => _call<void>('saveEnroll');

  @override
  void dispose() {
    _closed = true;
    unawaited(_events.cancel());
    // Hủy đếm ngược / thu và bỏ bản nháp chưa lưu.
    unawaited(
      _channel.invokeMethod<void>('closeEnroll').catchError((Object _) {}),
    );
    super.dispose();
  }
}
